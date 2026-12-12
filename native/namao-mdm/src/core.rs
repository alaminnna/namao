//! Transport-agnostic core of the NAMAO <-> mdm-engine bridge.
//!
//! The JNI layer in `lib.rs` (Android only) forwards calls here; host tests
//! exercise this module directly. One `Core` owns a multi-thread Tokio
//! runtime and a map of running `mdm_engine::Download`s keyed by the
//! caller's download id. Pause is `cancel` (the engine closes its
//! connections and persists resume state); resume is `start` again, which
//! uses `Download::resume_or_start` so a state file on disk wins over a
//! fresh start — process death included.

use mdm_engine::download::{
    Destination, Download, Error as EngineError, Options, Request, State,
};
use mdm_engine::hosts::HostLimits;
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::Duration;
use tokio::runtime::Runtime;
use url::Url;

pub struct StartParams {
    pub url: String,
    pub dest_path: PathBuf,
    pub headers: Vec<(String, String)>,
    pub connections: u32,
    /// Bytes/s; 0 = unlimited.
    pub speed_limit_bps: u64,
    /// Per-request byte cap (0 = none). YouTube's media servers serve ~10 MB
    /// ranges at full speed and a whole file at a fraction of it (upstream
    /// notes/ENGINE.md, Options::request_cap).
    pub request_cap_bytes: u64,
    pub max_retries: u32,
}

pub struct Core {
    runtime: Runtime,
    host_limits: Arc<HostLimits>,
    downloads: std::sync::Mutex<HashMap<String, Download>>,
}

impl Core {
    pub fn new(worker_threads: usize) -> Result<Core, String> {
        let runtime = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(worker_threads.max(2))
            .enable_all()
            .build()
            .map_err(|e| format!("tokio runtime: {e}"))?;
        Ok(Core {
            runtime,
            host_limits: Arc::new(HostLimits::default()),
            downloads: std::sync::Mutex::new(HashMap::new()),
        })
    }

    /// Start (or resume) the download `id` writes to `params.dest_path`.
    /// Returns the JSON snapshot, or an error string starting with the
    /// structured kind (see `describe_error`).
    pub fn start(&self, id: &str, params: StartParams) -> Result<String, String> {
        let url = Url::parse(&params.url).map_err(|e| format!("bad_url: {e}"))?;

        let mut headers = http::HeaderMap::new();
        for (name, value) in &params.headers {
            if let (Ok(name), Ok(value)) = (
                http::HeaderName::from_bytes(name.as_bytes()),
                http::HeaderValue::from_str(value),
            ) {
                // HeaderMap::insert replaces, so add one Cookie/User-Agent only.
                headers.insert(name, value);
            }
        }

        let mut opts = Options::default();
        opts.max_connections = params.connections.clamp(1, 32);
        opts.speed_limit = (params.speed_limit_bps > 0).then_some(params.speed_limit_bps);
        opts.request_cap = (params.request_cap_bytes > 0).then_some(params.request_cap_bytes);
        opts.max_retries = params.max_retries.max(1);
        opts.host_limits = Some(self.host_limits.clone());
        // A little patience on mobile networks: mdm defaults probe with
        // 30 s connect / 30 s read silence, which is right; keep them.
        opts.connect_timeout = Duration::from_secs(20);
        opts.read_timeout = Duration::from_secs(30);
        opts.save_interval = Duration::from_secs(2);

        let dest = Destination::File(params.dest_path.clone());
        let req = Request {
            url,
            headers,
            dest,
        };
        let state_file = mdm_engine::state::state_path(Path::new(&params.dest_path));

        // Replace any finished handle under this id; a still-running one
        // is cancelled first so two writers never share a destination.
        let previous = self
            .downloads
            .lock()
            .unwrap()
            .insert(id.to_string(), {
                // `Download::start` spawns on the current runtime: enter
                // ours for the (non-blocking) spawn call.
                let _guard = self.runtime.enter();
                Download::resume_or_start(state_file, req, opts, None, 0)
            });
        if let Some(old) = previous {
            old.cancel();
        }

        Ok(self.snapshot_json(id))
    }

    pub fn cancel(&self, id: &str) {
        if let Some(dl) = self.downloads.lock().unwrap().get(id) {
            dl.cancel();
        }
    }

    pub fn set_speed_limit(&self, id: &str, bps: u64) {
        if let Some(dl) = self.downloads.lock().unwrap().get(id) {
            dl.set_speed_limit((bps > 0).then_some(bps));
        }
    }

    /// Forget a finished handle (Kotlin calls this after a terminal state
    /// so the map does not grow for the process lifetime).
    pub fn forget(&self, id: &str) {
        self.downloads.lock().unwrap().remove(id);
    }

    pub fn snapshot_json(&self, id: &str) -> String {
        let guard = self.downloads.lock().unwrap();
        let Some(dl) = guard.get(id) else {
            return serde_json::json!({ "state": "missing" }).to_string();
        };
        let snap = dl.snapshot();
        let (kind, http_status) = match &snap.failure {
            Some(err) => describe_error(err),
            None => (String::new(), None),
        };
        let speed_bps: u64 = snap
            .connections
            .iter()
            .map(|c| c.speed)
            .sum::<u64>();
        let receiving = snap
            .connections
            .iter()
            .filter(|c| matches!(c.status, mdm_engine::download::ConnStatus::Receiving))
            .count();
        serde_json::json!({
            "state": state_name(snap.state),
            "downloaded": snap.downloaded,
            "size": snap.size,
            "resumable": snap.resumable,
            "speed_bps": speed_bps,
            "connections": snap.connections.len(),
            "receiving": receiving,
            "file": snap.file.as_ref().map(|p| p.to_string_lossy().into_owned()),
            "error": snap.error,
            "error_kind": kind,
            "http_status": http_status,
        })
        .to_string()
    }
}

pub fn state_name(state: State) -> &'static str {
    match state {
        State::Probing => "probing",
        State::Downloading => "downloading",
        State::Verifying => "verifying",
        State::Merging => "merging",
        State::Completing => "completing",
        State::Stopping => "stopping",
        State::Done => "done",
        State::Failed => "failed",
        State::Cancelled => "cancelled",
    }
}

/// Map an engine error onto NAMAO's structured kinds. Kinds mirror the
/// Kotlin `ExtractionErrorKind`/download error taxonomy; `http_status` is
/// set whenever the server answered with a status, so Kotlin can trigger
/// its existing fresh-URL recovery for 403.
pub fn describe_error(err: &EngineError) -> (String, Option<u16>) {
    match err {
        EngineError::Status(status) => {
            let code = status.as_u16();
            (format!("http_{code}"), Some(code))
        }
        EngineError::Throttled(status, _) => {
            let code = status.as_u16();
            (format!("http_{code}"), Some(code))
        }
        EngineError::Http(inner) => {
            if let Some(code) = inner.status() {
                let code = code.as_u16();
                (format!("http_{code}"), Some(code))
            } else {
                ("network".to_string(), None)
            }
        }
        EngineError::BotCheck => ("bot_check".to_string(), Some(403)),
        EngineError::LinkExpired => ("expired_url".to_string(), Some(410)),
        EngineError::FileChanged => ("file_changed".to_string(), None),
        EngineError::BadRange(_) | EngineError::RangesUnavailable => {
            ("range".to_string(), None)
        }
        EngineError::NoRanges | EngineError::ShortBody => ("range".to_string(), None),
        EngineError::NoSpace { .. } | EngineError::DiskFull | EngineError::TooBigForDrive { .. } => {
            ("storage".to_string(), None)
        }
        EngineError::Io(_) => ("storage".to_string(), None),
        EngineError::Cancelled => ("cancelled".to_string(), None),
        EngineError::Net { .. } => ("network".to_string(), None),
        EngineError::GotWebPage | EngineError::NotTheFile { .. } => {
            ("not_the_file".to_string(), None)
        }
        EngineError::ChecksumMismatch(_) | EngineError::Undecodable { .. } => {
            ("corrupt".to_string(), None)
        }
        EngineError::Certificate(_) | EngineError::NoCertificates => {
            ("tls".to_string(), None)
        }
        EngineError::Refused(_) => ("refused".to_string(), None),
        EngineError::BadState(_) => ("bad_state".to_string(), None),
        EngineError::DestinationUnavailable(_) | EngineError::DriveGone => {
            ("storage".to_string(), None)
        }
        EngineError::InUse(_) => ("in_use".to_string(), None),
        EngineError::PathTooLong(_) => ("storage".to_string(), None),
        EngineError::Adapter(_) => ("network".to_string(), None),
        EngineError::FtpReply { .. } => ("ftp".to_string(), None),
        EngineError::Zip(_) => ("corrupt".to_string(), None),
        EngineError::SlowConnection => ("slow_connection".to_string(), None),
    }
}
