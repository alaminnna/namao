# Native engine provenance & licensing

NAMAO's download engine is the **actual `mdm-engine` Rust crate** from
[Mister Download Manager](https://github.com/anefzaoui/misterdownloadmanager)
by Ahmed Nefzaoui, vendored (not reimplemented) under `native/crates/engine/`.

- Upstream repository: https://github.com/anefzaoui/misterdownloadmanager
- Pinned upstream commit: `d2fd45b` ("README: translations can be fixed on
  Weblate, in the browser (#2923)")
- Vendored path upstream: `crates/engine/` (`src/` plus its `Cargo.toml`,
  adapted as documented below). Upstream desktop crates (`crates/app`,
  `crates/cli`, `crates/ipc`, `crates/tools`, `crates/labserver`, â€¦) are
  **not** vendored and NAMAO does not ship MDM's desktop executable.
- License: **GPL-3.0-or-later** (upstream `crates/engine/Cargo.toml`:
  `license.workspace = true`, workspace: `GPL-3.0-or-later`). The full
  license text is in `LICENSE-GPL-3.0.txt` in this folder (copied verbatim
  from upstream's `LICENSE`). NAMAO as a whole is already distributed under
  GPL-3.0 (see `../ATTRIBUTION.md`), so the vendored engine's copyleft
  obligations are met by keeping NAMAO's source available under GPL-3.0
  together with this notice. Copyright notices in upstream files are
  preserved; no upstream source file carries a per-file copyright header
  (modules open with `//!` doc comments), so provenance is recorded here
  and in `crates/engine/Cargo.toml` (`authors.workspace = true` â†’
  Ahmed Nefzaoui).

## NAMAO patches to the vendored engine (complete list)

Every patch is marked `NAMAO patch` at the change site:

1. `crates/engine/Cargo.toml` â€” `browser-connection` (wreq/BoringSSL) is no
   longer a default feature (NAMAO builds the engine with
   `default-features = false`): BoringSSL needs CMake/NASM/libclang, and
   NAMAO does not need the browser-impersonation fallback. `pac`
   (QuickJS proxy auto-config) became an optional feature, off by default;
   upstream's Android bindgen variant of `rquickjs` was dropped with it.
   Test-only dev-dependencies for upstream's excluded `tests/` dir
   (mdm-labserver, cap) were removed.
2. `crates/engine/src/lib.rs` â€” `pub mod pac` gated on `#[cfg(feature = "pac")]`.
3. `crates/engine/src/download.rs`, `browserlike.rs`, `ftp.rs` â€” the
   `Proxy::Pac` arms keep upstream behaviour when the `pac` feature is on;
   when it is off they fall back to the system proxy / direct, exactly as
   upstream treats a PAC script that fails to run. Android apps have no
   PAC settings to honour.
4. `native/Cargo.toml` (new) â€” a standalone workspace reproducing upstream's
   workspace dependency versions verbatim, so the vendored crate builds
   outside the upstream monorepo.

No download-logic code (probe, planner, workers, resume state, limiter,
TLS, DNS, sites, naming, verification) was altered.

## The JNI bridge (`namao-mdm/`)

`namao-mdm` is NAMAO's own crate (GPL-3.0, same as NAMAO). It exposes
`mdm-engine` to Kotlin via JNI: start/resume-or-start a download to an
exact destination path, poll a JSON snapshot (state, bytes, size,
connection count, structured error), cancel (which is also pause â€”
resume state is persisted by the engine), and change the speed limit
live. Android TLS verification is initialised through
`rustls-platform-verifier`'s Android component, following the pattern of
upstream's own Android native library (`crates/android/src/lib.rs`:
`rustls_platform_verifier::android::init_with_env`). Resume state files
are kept in the app's private storage via the engine's own
`state::keep_states_in` (the mechanism upstream added for Android).

Build: `scripts/build-mdm-android.ps1` (see `../docs/MDM-INTEGRATION.md`).

