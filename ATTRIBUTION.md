# Attribution & Credits

Namao is developed by AL AMIN (Alaminnna) and released under GPL-3.0.

Credits and architectural inspirations:
- **Kite** & **Seal** — Material 3 downloader UX, queue patterns, cookie workflow, and Telegram integration inspiration.
- **Mister Download Manager (mdm-engine)** by Ahmed Nefzaoui — NAMAO's download engine is the actual upstream `mdm-engine` Rust crate, vendored under `native/crates/engine` (pinned commit `d2fd45b`, GPL-3.0-or-later; see `native/NOTICE.md` and `docs/MDM-INTEGRATION.md`). Builds as `libnamao_mdm.so` via `native/namao-mdm` (JNI bridge).
- **AndroidX / Jetpack Compose / Material 3 / Room / DataStore / Navigation / Browser** — Google LLC (Apache-2.0).
- **OkHttp & Okio** — Square, Inc. (Apache-2.0).
- **Coil** — Coil Contributors (Apache-2.0).
- **Plus Jakarta Sans & JetBrains Mono** — Google Fonts (SIL Open Font License 1.1).
