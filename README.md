# Namao

A fast, Material 3 Expressive Android media & file download manager powered by a dual-engine architecture: a vendored Rust multi-connection engine (**MDM**) and **yt-dlp**.

## Highlights

- **Dual Download Engines**
  - **MDM Engine (Default)**: Vendored Rust `mdm-engine` (`libnamao_mdm.so`) with dynamic segment splitting, work-stealing, per-host connection caps, and pause/resume persistence, paired with a Kotlin `SegmentedDownloadEngine` fallback.
  - **yt-dlp Native Engine (Optional / Auto-Fallback)**: Uses `yt-dlp`'s built-in downloader for large videos (`> 50 MB` or `1080p+` YouTube) and tricky CDNs, with automatic `UpdateChannel.NIGHTLY` updates.
- **Fast Extraction Pipeline**
  - Sub-second parallel InnerTube (`TVHTML5` + `WEB`) extraction for YouTube, plus fast OkHttp extractors for TikTok and Reddit, falling back to `yt-dlp` for **1,000+ websites**.
  - On-device `MediaMuxer` video+audio merging (no 132 MB FFmpeg binary bundled) and 1-tap **Best MP3** (`320 / 256 / 128 kbps`) & **Best Video** options.
- **Material 3 Expressive UI**
  - Floating pill navigation bar, `ContainedLoadingIndicator()` extraction modal with 1:1 finger-tracking scroll, redesigned Active / Done / Failed download cards with live speed & ETA pills, and vertical section-based Settings.
- **Telegram Cloud Backup & Cookies**
  - Auto-upload finished downloads via Telegram Bot Token + User/Channel ID (`/getMe` + `/getChat` verified).
  - Encrypted cookie storage via WebView sign-in or `cookies.txt` import for private/age-gated media.

## Release Flavors & APK Sizes

| Flavor | ARM64 Release APK | Description |
| :--- | :--- | :--- |
| **`lite`** | **7.23 MB** | Fast Kotlin extractors + Rust MDM + Segmented + `MediaMuxer` + Telegram (no Python/`yt-dlp` payload) |
| **`full`** | **24.55 MB** | Everything in `lite` + bundled Python/`yt-dlp` runtime for 1,000+ websites |

## Tech Stack

- **UI**: Kotlin, Jetpack Compose, Material 3 Expressive (`1.5.0-alpha12`), Navigation Compose, Coil
- **Data & Background**: Room, DataStore Preferences, Foreground Service, MediaStore
- **Engines**: Rust `mdm-engine` via JNI (`cargo-ndk`), `OkHttp`, `youtubedl-android` (`yt-dlp`), Android `MediaMuxer`

## Building & Installing

### Debug (install & launch on connected device)
```powershell
.\scripts\dev-install.ps1
```

### Signed Release APKs (`lite` & `full`)
```powershell
$env:STORE_PASSWORD="your_store_password"
$env:KEY_PASSWORD="your_key_password"
.\gradlew.bat assembleRelease
```

Outputs are generated under `app/build/outputs/apk/lite/release/` and `app/build/outputs/apk/full/release/`.

## Developer

**AL AMIN (Al A Min)**  
Website: [alaminnna.ami.bd](https://alaminnna.ami.bd) • GitHub: [@alaminnna](https://github.com/alaminnna)
