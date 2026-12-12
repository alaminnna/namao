# NAMAO × mdm-engine integration

NAMAO's file-download engine is the **actual `mdm-engine` Rust crate** from
[Mister Download Manager](https://github.com/anefzaoui/misterdownloadmanager)
(Ahmed Nefzaoui), vendored at `native/crates/engine` (pinned upstream commit
`d2fd45b`, GPL-3.0-or-later — see `native/NOTICE.md` for provenance, the
complete list of NAMAO patches, and licensing). It is not a reimplementation,
not the desktop executable, and not aria2/reqwest-only: probe, dynamic
segment planner, connection workers, resume state, speed limiter, per-host
connection learning, TLS/DNS and checksums are upstream code.

## Architecture

```
Kotlin UI (Home / Formats sheet / Downloads)
  └─ DownloadCoordinator ── downloadViaEngine()
       ├─ MdmNativeEngine (service/MdmNativeEngine.kt)   ← primary, JNI
       │    └─ libnamao_mdm.so (native/namao-mdm, cdylib)
       │         └─ mdm-engine 0.6.0-pre.1 (vendored, crates/engine)
       │              probe → Planner → workers → .mdm.part → rename
       ├─ SegmentedDownloadEngine (Kotlin port)           ← fallback only
       │    (used when libnamao_mdm.so is absent) + HLS segment fetcher
       └─ MediaMuxerHelper (+ FFmpeg binary via ProcessBuilder) for merges
MediaExtractorService ──► YtDlpExtractorService (extraction ONLY)
                           └─ built-in Kotlin extractors (fallback)
```

Rules kept: yt-dlp extracts metadata/formats and never downloads media
files; mdm-engine downloads direct media (MP4/WebM/audio/direct files);
HLS manifests go to the HLS playlist path, never into the file engine;
separate audio+video formats are downloaded as two files and merged
(MediaMuxer first, bundled FFmpeg stream-copy fallback).

## Engine mapping (Kotlin ↔ Rust)

| NAMAO concept | mdm-engine |
|---|---|
| `downloadFile(...)` | `Download::resume_or_start(state_path(dest), Request{url, headers, Destination::File(dest)}, Options, None, 0)` |
| Pause | `Download::cancel()` — engine closes connections, persists resume state (`Stopping → Cancelled`) |
| Resume / process-death recovery | same `resume_or_start`: a state file on disk wins; state lives in app-private `filesDir/mdm-states/` via upstream's `state::keep_states_in` |
| Speed limit (live) | `Options.speed_limit` + `Download::set_speed_limit` |
| Connections | `Options.max_connections` (user setting; engine's `HostLimits` learns per-host caps and retires excess workers) |
| YouTube throttling | `Options.request_cap = 10 MiB` for `googlevideo.com` (upstream: YT serves 10 MB ranges at full speed) |
| Progress | polled `Snapshot` JSON (state/downloaded/size/receiving-connections) at 10 Hz |
| Errors | `Error::Status/Throttled/…` → structured `error_kind` + `http_status`; 403 surfaces as `HttpStatusException` so the coordinator's fresh-URL recovery fires (and discards mdm state+part before re-resolving) |

Adaptive concurrency is upstream's: equal spread, then largest-segment
splitting (work stealing), slow-connection shedding/reconnect, stall
detection, and learned per-host caps. NAMAO's size-based connection
scaling (`DownloadRouter.scaleConnectionsForSize`) still bounds the
*requested* maximum per file size.

## Build

Prereqs (same shape upstream documents for its own Android build):
Rust MSVC toolchain with `aarch64-linux-android`, `armv7-linux-androideabi`,
`x86_64-linux-android` targets; Android SDK with NDK 28.2.13676358; CMake +
Ninja + Perl reachable (aws-lc-sys builds C sources for Android — the
script downloads the SDK CMake package if missing). `cargo-ndk` 4.1.2 is
installed by the script when absent.

```powershell
# phones (arm64) + emulator (x86_64); add armeabi-v7a for 32-bit devices
powershell -File scripts/build-mdm-android.ps1
.\gradlew.bat assembleDebug
# or let Gradle drive it:
.\gradlew.bat assembleDebug -Pmdm.native=true
```

Outputs land in `app/src/main/jniLibs/<abi>/libnamao_mdm.so` (git-ignored).
Without the `.so`, NAMAO falls back to the Kotlin engine port and logs it;
this never happens silently when the library was built for the device ABI.

## Extraction (yt-dlp) configuration

- Embedded runtime: `io.github.junkfood02.youtubedl-android` 0.18.1
  (Python + yt-dlp + FFmpeg binaries), warmed at app start
  (`YtDlpRuntime`); Kotlin extractors cover pre-ready calls.
- Arguments: `--dump-single-json --no-playlist -R 2 --socket-timeout 20`,
  cookies via a generated Netscape cookie file when the user has cookies
  for the site (public-first policy unchanged).
- Retry ladder: default player client → `youtube:player_client=ios,android`
  → `youtube:player_client=android,web`, retrying only on HTTP 403/network
  kinds. Errors are classified (`HTTP_400/403/429`, `AUTH_REQUIRED`,
  `NETWORK`, `NO_FORMATS`, `UNSUPPORTED`, …) from extractor output.
- Share links (`facebook.com/share/r/…`, `fb.watch`, `vm./vt.tiktok.com`,
  `instagram.com/share/…`) are canonicalized by following redirects with
  browser UA + cookies before extraction; known social hosts skip the
  direct-file Range probe (which Facebook answers 400).
- Loading sheet stages are real pipeline events (detect → resolve →
  extract → formats → prepare), with a 75 s extraction timeout.

Known yt-dlp limitations on Android: no JavaScript runtime (EJS) and no PO
token provider are bundled, so some YouTube formats may be missing on the
default client — the iOS/Android client ladder is the mitigation, and some
bot-checked videos will still refuse. DRM-protected content is never
attempted; private content works only with the user's own cookies.

## Verification (this integration)

- `native/`: upstream lockfile adopted verbatim (`Cargo.lock`); the one
  upstream unit test sensitive to dependency drift (`cookies` UTF-8, via
  `http` 1.5.0 vs 1.6.0 `HeaderValue::from_str`) passes under it.
- `cargo test -p mdm-engine --lib`: upstream's own suite (planner random
  simulation, download, cookies, naming, tls, …) against the vendored tree
  plus vendored `crates/labserver` test server.
- `cargo test -p namao-mdm --test engine_local`: bridge tests against a
  local Range server — multi-connection, pause→resume, no-Range fallback,
  structured HTTP 403, loopback benchmark (see final report numbers).
- Host yt-dlp CLI (same argument ladder) against real public URLs:
  YouTube/Facebook/Instagram extractions verified live; TikTok refused
  this host's IP (platform-side), reported as such.

## GPL-3.0

`mdm-engine` is GPL-3.0-or-later. NAMAO is GPL-3.0; the vendored sources,
this notice chain (`native/NOTICE.md`, `native/LICENSE-GPL-3.0.txt`,
`crates/engine/Cargo.toml` authorship) and NAMAO's source availability
satisfy the license. Do not strip upstream attribution when updating the
vendored tree.
