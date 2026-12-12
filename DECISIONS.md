# Architecture & Engineering Decisions

1. **Native Android (Kotlin + Jetpack Compose) Runtime**
   - This codebase is a native Android Gradle/Kotlin project (`com.example` / `com.aistudio.namao.dlmgrx`) with no Flutter, Cargo, or Rust NDK toolchain in the build container. Accordingly, all `mdm-engine` capabilities (`https://github.com/anefzaoui/misterdownloadmanager/tree/main/crates/engine/src`) are ported natively into Kotlin rather than shipping a stubbed JNI/Rust placeholder.

2. **Full MDM Download Engine Port (Kotlin)**
   - **1-RTT Probe (`probeRemoteFile`)**: Probes `Range: bytes=0-0` first with fallback to `HEAD`, parsing `Content-Range`, `Accept-Ranges`, `Content-Disposition`, and `ETag`/`Last-Modified`.
   - **Dynamic Segment Planner (`DynamicSegmentPlanner`)**: Partitions files into HTTP Range segments and dynamically splits the largest lagging active segment in half ("work stealing") whenever another worker finishes early and remaining bytes justify splitting.
   - **Buffered HTTP Keep-Alive Workers & Rate Limiting**: `OkHttpClient` configured with IPv4-first DNS resolution (`Inet4Address` sorted ahead of `Inet6Address`), `maxRequestsPerHost = 16`, 20-socket connection pool, `256 KB` buffered file writes, `100ms` (~10 Hz) progress cadence, `1500ms` Room checkpoint flushes, and a shared `TokenBucketLimiter`.
   - **Size-Based Connection Scaling & 403 Recovery**: Scales active connections cleanly (`<=512 KB -> 1`, `<2 MB -> 2`, `<15 MB -> 4`, `>=15 MB -> up to 16`) and automatically recovers from HTTP 403/416 CDN rejections by stripping spoofed `Referer`/`Origin` headers, stepping down to a single stream, or re-resolving fresh URLs before surfacing failure.

3. **YouTube Extraction, Deduplication & Unified Video + Audio**
   - Queries InnerTube (`ANDROID_VR`, `TVHTML5_SIMPLY_EMBEDDED_PLAYER`, `IOS`, `ANDROID`) with minimal headers (no web `Referer` on mobile client `googlevideo.com` URLs to prevent HTTP 403) and skips redundant `oembed` calls when metadata is already present.
   - `DownloadRouter.prepareDisplayFormats` filters storyboards/DRC audio duplicates, deduplicates resolution/codec/bitrate buckets, and synthesizes unified `Video + Audio` (`Auto Merge`) rows by pairing DASH video streams with compatible M4A/WebM audio muxed locally via `MediaMuxerHelper` (`MPEG_4` / `WEBM`).

5. **Actual mdm-engine Integration (supersedes decision 1's "no Rust toolchain" premise)**
   - The upstream `mdm-engine` crate is now vendored verbatim (`native/crates/engine` @ `d2fd45b`, GPL-3.0-or-later, upstream `Cargo.lock` adopted) and built to `libnamao_mdm.so` through the thin JNI bridge in `native/namao-mdm` (pattern follows upstream's own `crates/android` verifier init). It is NAMAO's primary download engine; the Kotlin port from decision 2 remains only as HLS segment fetcher + no-native-library fallback. See `docs/MDM-INTEGRATION.md` and `native/NOTICE.md` (patch list: `pac`/QuickJS feature-gated off for Android, `browser-connection`/BoringSSL off by default, test-only labserver vendored).

4. **UI, Dark Mode Contrast, Icons & Onboarding**
   - Explicit `onBackground`, `onSurface`, `onSurfaceVariant`, and `outline` tokens across all `SeedPalette` schemes; `OnboardingScreen` wraps content in `Surface(color = MaterialTheme.colorScheme.background)` with 4 pages including a Chrome Custom Tab **Star on GitHub** step prior to `POST_NOTIFICATIONS` permission.
   - Replaced raster launcher/system notification icons with vector `ic_stat_namao.xml`, vector adaptive launcher layers (`ic_launcher_foreground.xml` / `ic_launcher_background.xml`), density-specific PNG/round-masked mipmaps, and standardized `Icons.Rounded.*` UI iconography.
