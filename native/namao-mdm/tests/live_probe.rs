//! Live probe (not run in CI): downloads a real googlevideo URL captured
//! from the device DB (/tmp row4.json equivalent via env NAMAO_LIVE_URL_JSON)
//! through the vendored mdm-engine with NAMAO bridge settings.
//! Run: cargo test -p namao-mdm --test live_probe -- --nocapture

use namao_mdm::core::{Core, StartParams};
use std::time::{Duration, Instant};

#[ignore = "live network probe; set NAMAO_LIVE_URL_JSON (see file header)"]
#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn live_googlevideo_download() {
    let path = std::env::var("NAMAO_LIVE_URL_JSON").expect("set NAMAO_LIVE_URL_JSON");
    let txt = std::fs::read_to_string(&path).unwrap();
    let v: serde_json::Value = serde_json::from_str(&txt).unwrap();
    let url = v["resolvedUrl"].as_str().unwrap().to_string();
    let ua = v["headers"]["User-Agent"].as_str().unwrap_or("").to_string();

    let conns: u32 = std::env::var("NAMAO_LIVE_CONNS").ok().and_then(|s| s.parse().ok()).unwrap_or(8);
    let cap: u64 = std::env::var("NAMAO_LIVE_CAP").ok().and_then(|s| s.parse().ok()).unwrap_or(10 * 1024 * 1024);
    let dest = std::env::var("NAMAO_LIVE_DEST").unwrap_or_else(|_| {
        std::env::temp_dir().join("live_probe_out.mp4").to_string_lossy().into_owned()
    });
    let dest = std::path::PathBuf::from(dest);
    let _ = std::fs::remove_file(&dest);
    // Clean any prior engine state for this dest
    let part = format!("{}.mdm.part", dest.display());
    let _ = std::fs::remove_file(&part);
    let state = format!("{}.mdm.json", dest.display());
    let _ = std::fs::remove_file(&state);

    let core = Core::new(4).unwrap();
    let started = core.start(
        "live",
        StartParams {
            url,
            dest_path: dest.clone(),
            headers: vec![("User-Agent".into(), ua)],
            connections: conns,
            speed_limit_bps: 0,
            request_cap_bytes: cap,
            max_retries: 5,
        },
    );
    println!("start -> {started:?}");
    let deadline = Instant::now() + Duration::from_secs(120);
    loop {
        let snap: serde_json::Value = serde_json::from_str(&core.snapshot_json("live")).unwrap();
        println!("snap state={} downloaded={} size={:?} error_kind={} http_status={:?} error={:?}",
            snap["state"], snap["downloaded"], snap["size"], snap["error_kind"], snap["http_status"], snap["error"]);
        match snap["state"].as_str() {
            Some("done") => break,
            Some("failed") | Some("cancelled") => panic!("terminal failure: {snap}"),
            _ => {}
        }
        assert!(Instant::now() < deadline, "timeout");
        tokio::time::sleep(Duration::from_secs(1)).await;
    }
    println!("file size = {}", std::fs::metadata(&dest).unwrap().len());
    std::mem::forget(core);
}
