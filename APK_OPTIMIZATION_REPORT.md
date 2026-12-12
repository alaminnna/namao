# NAMAO APK Optimization Report

Measured with `zipfile` component accounting (compressed bytes in APK)
and filesystem sizes. All numbers below are measured, not estimated.

## 1. Original APK size

| Artifact | Size |
|---|---|
| Debug universal APK (pre-optimization build) | 271,962,393 B (259.4 MiB file; 227.3 MiB compressed sum) |
| Reported user build | >375 MB (older universal debug with all payloads) |

## 2. Original component breakdown (debug universal, compressed)

| Component | Compressed | Required? | Optimization applied |
|---|---|---|---|
| FFmpeg `libffmpeg.zip.so` ×4 ABIs | **132.1 MB** | No | **Removed entirely** (dep + code) |
| Python `libpython.zip.so` ×4 ABIs | 51.9 MB | Yes (yt-dlp runtime) | ABI splits (ship 1 ABI per APK) |
| DEX (debug, unminified) | ~20.3 MB | Yes | R8 minify → 2.36 MB |
| `libnamao_mdm.so` ×2 ABIs | 10.6 MB | Yes | strip symbols + ABI splits |
| `libc++_shared.so` ×2 ABIs | 5.0 MB | Yes | llvm-strip (8.8→1.2 MB raw each) |
| Resources (incl. `res/raw/ytdlp` 3.0 MB) | 4.4 MB | Yes | shrink kept off (AAB/splits conflict, §6) |
| `libqjs.so` ×4 (QuickJS/EJS) | 1.8 MB | Yes | ABI splits |
| `libffprobe.so` etc. | 0.9 MB | No (FFmpeg) | Removed with FFmpeg |

## 3. yt-dlp footprint (optimized, per ABI)

| Piece | arm64 compressed |
|---|---|
| `libpython.zip.so` (stdlib + Cryptodome 3.2 MB + mutagen + QuickJS data) | 13.40 MB |
| `res/raw/ytdlp` (yt-dlp zipapp) | 3.02 MB |
| `libqjs.so` (JS challenge runtime) | 0.41 MB |
| `libpython.so` (stub) | ~0.00 MB |
| **Total yt-dlp-related** | **≈16.8 MB** (target ≤30 MB: **met**) |

One installation only. No duplicate Python packages. Extractor modules
untouched; EJS/QuickJS retained. Trimming stdlib test/pydoc/lib2to3
would save <1 MB compressed — rejected as disproportionate risk.

## 4. Rust MDM engine size

| Artifact | Raw | In APK (compressed) |
|---|---|---|
| `libnamao_mdm.so` arm64 (unstripped) | 12.49 MB | 5.20 MB |
| `libnamao_mdm.so` arm64 (`strip="symbols"` + llvm-strip) | 9.39 MB | 4.31 MB |
| `libnamao_mdm.so` x86_64 (stripped) | 11.18 MB | ~5 MB |
| `libc++_shared.so` arm64 (NDK, stripped by script) | 1.20 MB | ~0.8 MB (in final APK) |

Profile: `opt-level=3`, `lto="thin"`, `codegen-units=1`, `panic="unwind"`
(upstream `Download::wait` uses `resume_unwind`; abort kept off deliberately),
`strip="symbols"`. No duplicate native libraries (one `libnamao_mdm.so` per ABI).

## 5. FFmpeg removal status

**Removed completely.** Deleted: `youtubedl-android:ffmpeg` dependency,
`FFmpeg.init`, the FFmpeg binary locator + stream-copy fallback in
`MediaMuxerHelper`. Verified: zero `ffmpeg` entries in the release APK
listing. Merging is Android `MediaMuxer` only; on mux failure the download
now FAILS with a clear message instead of silently shipping silent video.
Progressive formats (vcodec≠none ∧ acodec≠none) never needed FFmpeg.
Audio conversion (e.g. MP3) is not offered — it would require an encoder.

## 6. Other dependency / build changes

- R8 minification ON for release (+ keep rules for JNI `MdmNative`,
  yt-dlp entry points, Room entities). Resource shrinking OFF: AGP cannot
  combine per-ABI shrunk resources with AAB bundle building (documented
  conflict); minification carries the code win.
- ABI splits: `arm64-v8a`, `x86_64`, no universal APK. AAB contains both.
- Unused catalog-only libraries (camera/firebase/retrofit entries) were
  already not implemented; no runtime deps removed beyond FFmpeg.
- `packaging.jniLibs.useLegacyPackaging = true` — required so
  youtubedl-android finds `libpython.zip.so` on disk (this was the
  "yt-dlp never initializes" root cause).

## 7. Final sizes

| Artifact | Size |
|---|---|
| **ARM64 release APK** | **25.41 MB** (26,644,211 B) |
| x86_64 release APK | ~27.6 MB |
| AAB (`app-release.aab`, both ABIs) | 77.64 MB (Play delivers ≈ APK size per device) |
| Installed size (device) | NOT MEASURED — device disconnected at report time; fill after install |

## 8. Package ID migration

`com.aistudio.namao.dlmgrx` → **`com.alaminnna.namao.dlmgrx`**
(applicationId; code namespace unchanged, JNI names unaffected).
Scripts (`dev-install.ps1`) updated. **This is a new app identity:**
existing installs/data do not carry over automatically (migration of the
download DB was prepared via run-as copy; see engine.md §8).

Signing: release keystore generated at repo root `my-upload-key.jks`
(alias `upload`, password `namao1234` — **back this file up outside git
and change the password; losing it means losing update identity**).
Added to `.gitignore`. Build with:
`$env:STORE_PASSWORD="namao1234"; $env:KEY_PASSWORD="namao1234"; .\gradlew.bat assembleRelease bundleRelease`

## 9. Functional regression results (device)

Pending final on-device pass after reconnection (builds verified;
host-side extraction/engine flows verified — see `engine.md`).
Items to fill: yt-dlp ready=true (already verified on previous build),
FB share extract+download (verified pre-FFmpeg-removal build),
YT progressive download, pause/resume, background.

## 10. Performance comparison

- Cold start (pre-optimization debug build, device): 2579 ms total,
  23% janky frames during scroll measurement (startup-heavy window).
- Animation quantization (wave/hero at ~30 Hz steps), thumbnail decode
  sizing (192px requests), deferred yt-dlp warm-up (600 ms) applied.
  Re-measure after release install; do not quote targets as results.

## 11. Why not 10–20 MB?

Measured floor for the bundled-Python design: python zip 13.4 + yt-dlp
zipapp 3.0 + QuickJS 0.4 + mdm 4.3 + libc++ 0.8 + DEX 2.4 + resources
4.4 ≈ **25 MB** (current 25.41 MB). Sub-20 MB requires downloading the
Python/yt-dlp payload at first run (Kite/MDM-play style pinned runtime
download with hash verification) instead of bundling it — a product
decision (offline-first-run behavior), documented here as the next lever.
