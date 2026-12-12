//! Host integration tests: the vendored mdm-engine (via namao-mdm core)
//! against a local HTTP server. No external network, no labserver crate.

use namao_mdm::core::{Core, StartParams};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::time::{Duration, Instant};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpListener;

struct ServerCfg {
    body: Vec<u8>,
    support_ranges: AtomicBool,
    delay_ms: AtomicBool,
    requests: std::sync::Mutex<Vec<String>>,
}

async fn serve(cfg: Arc<ServerCfg>, listener: TcpListener) {
    loop {
        let Ok((mut socket, _)) = listener.accept().await else {
            return;
        };
        let cfg = cfg.clone();
        tokio::spawn(async move {
            let mut buf = vec![0u8; 8192];
            let mut head = Vec::new();
            loop {
                match socket.read(&mut buf).await {
                    Ok(0) | Err(_) => return,
                    Ok(n) => {
                        head.extend_from_slice(&buf[..n]);
                        if head.windows(4).any(|w| w == b"\r\n\r\n") {
                            break;
                        }
                    }
                }
            }
            let text = String::from_utf8_lossy(&head).to_string();
            cfg.requests.lock().unwrap().push(text.clone());
            let mut lines = text.lines();
            let first = lines.next().unwrap_or_default();
            let method = first.split_whitespace().next().unwrap_or("GET");
            let range = lines.find_map(|l| {
                let l = l.to_ascii_lowercase();
                l.strip_prefix("range: bytes=")
                    .map(|r| r.trim().to_string())
            });
            let accept_ranges = cfg.support_ranges.load(Ordering::SeqCst);

            if method == "HEAD" {
                let resp = format!(
                    "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nAccept-Ranges: {}\r\nConnection: close\r\n\r\n",
                    cfg.body.len(),
                    if accept_ranges { "bytes" } else { "none" }
                );
                let _ = socket.write_all(resp.as_bytes()).await;
                return;
            }

            let (status, payload, extra) = match (&range, accept_ranges) {
                (Some(r), true) => {
                    let mut parts = r.split('-');
                    let start: usize = parts.next().and_then(|s| s.parse().ok()).unwrap_or(0);
                    let end: usize = parts
                        .next()
                        .and_then(|s| if s.is_empty() { None } else { s.parse().ok() })
                        .unwrap_or(cfg.body.len() - 1)
                        .min(cfg.body.len() - 1);
                    let payload = cfg.body[start..=end].to_vec();
                    (
                        "206 Partial Content",
                        payload,
                        format!(
                            "Content-Range: bytes {}-{}/{}\r\nAccept-Ranges: bytes\r\n",
                            start,
                            end,
                            cfg.body.len()
                        ),
                    )
                }
                _ => (
                    "200 OK",
                    cfg.body.clone(),
                    "Accept-Ranges: none\r\n".to_string(),
                ),
            };
            let resp = format!(
                "HTTP/1.1 {}\r\nContent-Length: {}\r\nContent-Type: application/octet-stream\r\n{}Connection: close\r\n\r\n",
                status,
                payload.len(),
                extra
            );
            if socket.write_all(resp.as_bytes()).await.is_err() {
                return;
            }
            if cfg.delay_ms.load(Ordering::SeqCst) {
                for chunk in payload.chunks(16 * 1024) {
                    if socket.write_all(chunk).await.is_err() {
                        return;
                    }
                    tokio::time::sleep(Duration::from_millis(5)).await;
                }
            } else {
                let _ = socket.write_all(&payload).await;
            }
        });
    }
}

fn pattern_bytes(n: usize) -> Vec<u8> {
    (0..n).map(|i| ((i * 31 + 7) % 251) as u8).collect()
}

async fn start_server(body: Vec<u8>, support_ranges: bool, delay: bool) -> (String, Arc<ServerCfg>) {
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    let cfg = Arc::new(ServerCfg {
        body,
        support_ranges: AtomicBool::new(support_ranges),
        delay_ms: AtomicBool::new(delay),
        requests: std::sync::Mutex::new(Vec::new()),
    });
    let server_cfg = cfg.clone();
    tokio::spawn(serve(server_cfg, listener));
    (format!("http://{addr}/file.bin"), cfg)
}

fn params(url: &str, dest: &std::path::Path, connections: u32) -> StartParams {
    StartParams {
        url: url.to_string(),
        dest_path: dest.to_path_buf(),
        headers: vec![("User-Agent".into(), "NAMAO-Test/1.0".into())],
        connections,
        speed_limit_bps: 0,
        request_cap_bytes: 0,
        max_retries: 3,
    }
}

fn snapshot(core: &Core, id: &str) -> serde_json::Value {
    serde_json::from_str(&core.snapshot_json(id)).unwrap()
}

async fn wait_state(core: &Core, id: &str, want: &str, timeout: Duration) -> serde_json::Value {
    let deadline = Instant::now() + timeout;
    loop {
        let snap = snapshot(core, id);
        if snap["state"] == want {
            return snap;
        }
        if snap["state"] == "failed" && want != "failed" {
            panic!("download failed while waiting for {want}: {snap}");
        }
        assert!(Instant::now() < deadline, "timeout waiting for {want}, last: {snap}");
        tokio::time::sleep(Duration::from_millis(50)).await;
    }
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn multi_connection_download_completes() {
    let body = pattern_bytes(2 * 1024 * 1024);
    let (url, _cfg) = start_server(body.clone(), true, false).await;
    let dir = tempfile::tempdir().unwrap();
    let dest: PathBuf = dir.path().join("out.bin");
    let core = Arc::new(Core::new(4).unwrap());

    core.start("t1", params(&url, &dest, 8)).unwrap();
    let snap = wait_state(&core, "t1", "done", Duration::from_secs(30)).await;
    assert_eq!(snap["size"].as_u64(), Some(body.len() as u64));
    assert_eq!(std::fs::read(&dest).unwrap(), body);
    // The Core owns a Tokio runtime: dropping it inside this test runtime
    // panics, so leak it (process-lifetime in production, via OnceLock).
    std::mem::forget(core);
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn pause_then_resume_completes() {
    let body = pattern_bytes(16 * 1024 * 1024);
    let (url, cfg) = start_server(body.clone(), true, true).await;
    let dir = tempfile::tempdir().unwrap();
    let dest: PathBuf = dir.path().join("out.bin");
    let core = Core::new(4).unwrap();

    core.start("t2", params(&url, &dest, 4)).unwrap();
    // Wait until some bytes land, then pause (cancel = engine persists state).
    let deadline = Instant::now() + Duration::from_secs(20);
    loop {
        let snap = snapshot(&core, "t2");
        if snap["downloaded"].as_u64().unwrap_or(0) > 64 * 1024 {
            break;
        }
        assert!(Instant::now() < deadline, "no progress: {snap}");
        tokio::time::sleep(Duration::from_millis(50)).await;
    }
    core.cancel("t2");
    wait_state(&core, "t2", "cancelled", Duration::from_secs(20)).await;

    cfg.delay_ms.store(false, Ordering::SeqCst);
    core.start("t2", params(&url, &dest, 4)).unwrap();
    let snap = wait_state(&core, "t2", "done", Duration::from_secs(30)).await;
    assert_eq!(snap["size"].as_u64(), Some(body.len() as u64));
    assert_eq!(std::fs::read(&dest).unwrap(), body);
    // The Core owns a Tokio runtime: dropping it inside this test runtime
    // panics, so leak it (process-lifetime in production, via OnceLock).
    std::mem::forget(core);
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn server_without_ranges_falls_back_to_single_stream() {
    let body = pattern_bytes(512 * 1024);
    let (url, _cfg) = start_server(body.clone(), false, false).await;
    let dir = tempfile::tempdir().unwrap();
    let dest: PathBuf = dir.path().join("out.bin");
    let core = Core::new(4).unwrap();

    core.start("t3", params(&url, &dest, 8)).unwrap();
    wait_state(&core, "t3", "done", Duration::from_secs(30)).await;
    assert_eq!(std::fs::read(&dest).unwrap(), body);
    // The Core owns a Tokio runtime: dropping it inside this test runtime
    // panics, so leak it (process-lifetime in production, via OnceLock).
    std::mem::forget(core);
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn http_403_surfaces_structured_status() {
    // Server that always answers 403: the snapshot must carry http_status
    // 403 so Kotlin can run its fresh-URL recovery.
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    tokio::spawn(async move {
        loop {
            let Ok((mut socket, _)) = listener.accept().await else {
                return;
            };
            tokio::spawn(async move {
                let mut buf = vec![0u8; 4096];
                let _ = socket.read(&mut buf).await;
                let _ = socket
                    .write_all(b"HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                    .await;
            });
        }
    });
    let dir = tempfile::tempdir().unwrap();
    let dest: PathBuf = dir.path().join("out.bin");
    let core = Core::new(4).unwrap();
    core.start(
        "t4",
        params(&format!("http://{addr}/file.bin"), &dest, 4),
    )
    .unwrap();
    let snap = wait_state(&core, "t4", "failed", Duration::from_secs(60)).await;
    assert_eq!(snap["http_status"].as_u64(), Some(403), "{snap}");
    assert_eq!(snap["error_kind"].as_str(), Some("http_403"), "{snap}");
    std::mem::forget(core);
}

/// Loopback throughput comparison, printed for the integration report.
/// Not an assertion about absolute speed (shared CI hardware).
#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn benchmark_loopback_connections() {
    let body = pattern_bytes(32 * 1024 * 1024);
    let (url, _cfg) = start_server(body.clone(), true, false).await;
    let core = Core::new(4).unwrap();
    for conns in [1u32, 4, 8, 16] {
        let dir = tempfile::tempdir().unwrap();
        let dest: PathBuf = dir.path().join("bench.bin");
        let id = format!("bench{conns}");
        let started = Instant::now();
        core.start(&id, params(&url, &dest, conns)).unwrap();
        wait_state(&core, &id, "done", Duration::from_secs(60)).await;
        let elapsed = started.elapsed();
        let mbps = body.len() as f64 / elapsed.as_secs_f64() / 1e6;
        eprintln!(
            "BENCH conns={conns} bytes={} elapsed_ms={} mib_s={mbps:.0}",
            body.len(),
            elapsed.as_millis()
        );
        assert_eq!(std::fs::read(&dest).unwrap().len(), body.len());
    }
    std::mem::forget(core);
}
