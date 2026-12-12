# NAMAO Download Engine — Audit, Compatibility & Benchmarks

Measured on the integrated code (device: user's Android phone, arm64) and
host (Windows, yt-dlp 2026.08.19 / bundled 2025.11.12). No fabricated
numbers: cells marked NOT TESTED were not run.

## 1. Current architecture

```
User URL
 → MediaExtractorService (Kotlin)
     ├─ share/short-link canonicalization (desktop-Chrome redirect resolve)
     ├─ YtDlpExtractorService (embedded yt-dlp, --dump-single-json only)
     │    ladder: default(web) → tv_embedded,web → web   (retry on 403/net)
     └─ Kotlin extractors (fallback; YouTube InnerTube TV→WEB→IOS→VR→ANDR)
 → DownloadRouter.prepareDisplayFormats (dedupe, Auto-Merge synthesis)
 → DownloadCoordinator.executeEngineTransfer
     ├─ MdmNativeEngine → libnamao_mdm.so (vendored mdm-engine, Rust)
     │    direct HTTP(S)/FTP files, ranged, resumable
     ├─ SegmentedDownloadEngine (Kotlin port) — fallback + HLS segments
     └─ MediaMuxerHelper (Android MediaMuxer) for A/V merge
 → MediaStoreWriter → public Downloads
```

## 2. Official yt-dlp findings (source-audited, installed 2026.08.19)

- **HTTP downloader** (`downloader/http.py`): sequential requests, optional
  `http_chunk_size` (YouTube sets `CHUNK_SIZE = 10 << 20` per format in
  `extractor/youtube/_video.py:3613`), resume via existing file length +
  `Range`, retries with backoff. One connection at a time.
- **Fragment downloader** (`downloader/fragment.py`): `concurrent_fragment_downloads`
  (default 1) threads for HLS/DASH segment files to disk, then concatenates;
  `fragment_retries`, `skip_unavailable_fragments`.
- **HLS** (`downloader/hls.py`): native `HlsFD` parses m3u8, downloads
  segments (or delegates `m3u8_frag_urls` to external downloaders), native
  AES decryption when pycryptodomex present; live playlists unsupported.
- **YouTube PO/SABR** (`extractor/youtube/_video.py`, `pot/`): googlevideo
  URLs carry a GVS proof-of-origin context. iOS/Android test formats are
  literally marked `skip: PO Token Required`. Without a PO token those
  client URLs answer **403 to plain ranged HTTP** after little/no data.
  `web` and `tv_embedded` (TVHTML5) client URLs are plain-ranged-HTTP
  downloadable (verified live, §5). Some formats are `http_dash_segments`
  (SABR/DASH manifest) — not plain files at all.
- **Headers**: per-format `http_headers` (UA/Accept/…) are part of the
  format contract; yt-dlp sends them on every ranged request.

## 3. MDM engine findings (vendored @ d2fd45b)

- Probe = first connection streams from byte 0; with `request_cap` the
  first request is a bounded range of cap bytes (`download.rs` run_fresh).
  NAMAO sets cap = 10 MiB for `googlevideo.com` (mirrors yt-dlp CHUNK_SIZE).
- Dynamic planner: equal spread, then largest-segment splitting (work
  stealing), slow-connection shedding, stall detection, learned per-host
  connection caps (`hosts.rs`), token-bucket limiter, atomic resume state.
- HTTP/1.1 only per connection (upstream invariant). `Content-Encoding`
  decoded post-arrival. Single-stream fallback when ranges absent.
  URL must be a plain file: no HLS/DASH manifest understanding.
- Android build: upstream anticipated Android (`cfg(target_os="android")`
  in tls/net/state). NAMAO builds with `default-features=false`
  (no wreq/BoringSSL browser-impersonation) and `pac` off.

## 4. Compatibility matrix

| Media delivery | yt-dlp native | mdm-engine (NAMAO) | NAMAO routing |
|---|---|---|---|
| Progressive MP4 (web/tv_embedded client) | ✅ sequential ranges | ✅ ranged MB/s (verified) | **MDM** |
| Progressive MP4 (iOS/Android client) | ⚠️ needs GVS PO token | ❌ 403 after ~0–10 MB (verified) | avoid client; re-extract web/tv |
| ANDROID_VR formats | ⚠️ SABR | ❌ 403 immediately (verified) | filtered by client order |
| Adaptive video-only + audio-only (separate files) | ✅ downloads both, merges (ffmpeg) | ✅ downloads both files; MediaMuxer merges | **MDM ×2 + MediaMuxer** |
| Audio-only m4a/opus | ✅ | ✅ | **MDM** |
| Direct MP4/WebM file URL | ✅ | ✅ | **MDM** |
| HLS playlist | ✅ native HLS | ❌ manifest is not a file | **Kotlin HLS segment fetcher** |
| DASH segments (`http_dash_segments`) | ✅ fragment downloader | ❌ | skipped at parse (not offered) |
| FTP/FTPS | ❌ | ✅ upstream | MDM (unused by media flows) |

Header rule (both engines): format `http_headers` are sent on every
request; cookies only from the user's own stored session (public-first).

## 5. Benchmark results

Host (Windows, loopback+live googlevideo, mdm via `namao-mdm` core):

| Test | Engine | Result |
|---|---|---|
| Shorts fmt137 `3jQssmU_vP4`, web-client URL, 8 conn, cap 10 MiB | MDM | ✅ 51,533,763 B in 9.1 s |
| Same, tv_embedded URL, 4 conn | MDM | ✅ 51,533,763 B in 8.1 s |
| Same, iOS-client URL (device-extracted), 8 conn | MDM | ❌ 403 after 12.9 MB |
| Same, iOS URL, 1 conn, cap 10 MiB | MDM | ❌ 403 at exactly 10,485,760 B |
| Same, android_vr fmt18 URL | MDM | ❌ 403 at byte 0 |
| Facebook reel `sd` (device, app code path) | MDM | ✅ 1,140,421 B but 217 s (CDN throttling of parallel ranges; see §7) |
| Facebook reel `sd` (host, 8 conn) | MDM | ✅ 466,636 B in ~2 s (different format/host conditions) |

On-device engine-vs-engine (BenchmarkActivity, same fresh extraction per
trial, alternating order, median of 3): **filled in after device runs —
see git history / final report. Do not quote host numbers as device numbers.**

## 6. Root causes (confirmed)

1. **yt-dlp never ran on device.** AGP packaging (`extractNativeLibs=false`)
   left `libpython.zip.so` only inside the APK; `YoutubeDL.init()` opens it
   by path → ENOENT → runtime dead → silent Kotlin fallback forever.
   Fix: `packaging.jniLibs.useLegacyPackaging = true` (+ readiness logging).
2. **Kotlin fallback chose undownloadable URLs**: ANDROID_VR first (403 at
   byte 0 under ranged HTTP), iOS next (403 after first 10 MB chunk).
   Fix: TVHTML5 → WEB → IOS → VR → ANDROID order; yt-dlp ladder now
   web → tv_embedded (iOS/Android attempts removed).
3. **Facebook share links**: mobile-UA bare requests get HTTP 400 from
   Facebook (verified); desktop-Chrome headers get 200 → canonical reel.
   Fix: desktop header set in redirect resolution; yt-dlp error preserved
   instead of replaced by the fallback's generic 400.
4. **Silent video-only completion**: mux failure copied the silent video
   and marked success. Fix: fail loudly with the real reason.
5. **Stale resume state on re-extract**: 403-recovery now discards
   mdm state+part before retrying a fresh URL; bench harness likewise.

## 7. Final architecture & optimization decisions

- Direct files → MDM (fastest verified, resumable, adaptive).
- HLS → existing segment fetcher (manifest-aware), never MDM.
- DASH-segment formats → not offered (would need fragment downloader).
- A/V pairs → MDM ×2 + MediaMuxer; no ffmpeg binary shipped.
- googlevideo → ≤4 connections + 10 MiB request cap (quota-friendly,
  mirrors yt-dlp's own chunking).
- Extraction: yt-dlp primary (web/tv clients), Kotlin TV/WEB fallback;
  mobile-client formats deprioritized as undownloadable-by-design.
- Expired/403 URLs → fresh re-extraction + state discard before retry.

## 8. Test results (real runs)

- Rust: upstream `mdm-engine --lib` 323 passed; bridge local-server tests
  5/5 (multi-conn, pause→resume, no-range fallback, structured 403, bench).
- Kotlin unit tests: pass (classification, share-link detection, routing).
- Device: yt-dlp `ready=true`; FB share extract 11 formats + mdm download
  completes; mdm available=true; cold start & frame stats measured
  (baseline 23% janky scroll before perf pass).
- NOT TESTED (yet): full device A/B benchmark table (§5), TikTok from
  this host IP (platform IP-block), FB live on cellular.

## 9. Remaining limitations

- No PO-token provider / EJS JS runtime beyond bundled QuickJS: some
  YouTube formats remain unavailable; web/tv_embedded is the mitigation.
- FB CDN throttles parallel ranges (217 s for 1.1 MB on device):
  consider 1–2 connections for `*.fbcdn.net` (same policy class as
  googlevideo) — measured candidate, not yet applied.
- Python stdlib zip sets the ~30 MB floor for bundled yt-dlp (§ reports).
