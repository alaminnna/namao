//! NAMAO's JNI bridge over the vendored `mdm-engine` crate (Mister Download
//! Manager, GPL-3.0-or-later; see ../NOTICE.md).
//!
//! Kotlin side: `com.example.service.MdmNative`. Every export takes plain
//! strings/numbers and returns JSON strings, so the Kotlin engine wrapper
//! stays free of JNI object plumbing. Signature style (`EnvUnowned` +
//! `with_env`, closures returning `jni::errors::Result<T>`) follows
//! upstream's own Android native library (`crates/android/src/browser.rs`)
//! for jni 0.22. On non-Android targets this crate is just the
//! transport-agnostic `core` module (host tests).

pub mod core;

#[cfg(target_os = "android")]
mod jni_bridge {
    use crate::core::{Core, StartParams};
    use jni::errors::Result as JniResult;
    use jni::objects::{JClass, JObject, JString};
    use jni::sys::{jboolean, jint, jlong, jstring};
    use std::path::PathBuf;
    use std::sync::OnceLock;

    static CORE: OnceLock<Core> = OnceLock::new();

    fn core() -> Result<&'static Core, String> {
        CORE.get().ok_or_else(|| "engine_not_initialized".to_string())
    }

    /// A Java string argument as Rust's, "" for null.
    fn text(env: &mut jni::Env, s: &JString) -> String {
        if s.is_null() {
            return String::new();
        }
        s.try_to_string(env).unwrap_or_default()
    }

    /// Rust's string to Java's; null on failure.
    fn java<'a>(env: &mut jni::Env<'a>, s: String) -> JniResult<JString<'a>> {
        env.new_string(s)
    }

    /// nativeInit(context, statesDir): registers Android's TLS verifier
    /// (rustls-platform-verifier Android component, shipped as a Kotlin
    /// dependency) and points the engine's resume-state files at the app's
    /// private storage (`state::keep_states_in`, upstream's Android
    /// mechanism: shared-storage FUSE renames are not atomic).
    #[unsafe(no_mangle)]
    pub extern "system" fn Java_com_example_service_MdmNative_nativeInit<'local>(
        mut env: jni::EnvUnowned<'local>,
        _class: JClass<'local>,
        context: JObject<'local>,
        states_dir: JString<'local>,
    ) -> jboolean {
        env.with_env(|env| -> JniResult<bool> {
            let dir = text(env, &states_dir);
            let verifier_ok =
                rustls_platform_verifier::android::init_with_env(env, context).is_ok();
            let states_ok = if dir.is_empty() {
                // No dir given: engine keeps states beside destinations.
                true
            } else {
                mdm_engine::state::keep_states_in(PathBuf::from(dir)).is_ok()
            };
            let core_ok = CORE
                .set(Core::new(4).expect("tokio runtime"))
                .is_ok()
                || CORE.get().is_some();
            Ok(verifier_ok && states_ok && core_ok)
        })
        .resolve::<jni::errors::ThrowRuntimeExAndDefault>()
    }

    /// nativeStart(id, url, destPath, headersJson, connections,
    /// speedLimitBps, requestCapBytes, maxRetries) -> snapshot JSON or
    /// "kind: message" error. Resumes from the engine's state file when one
    /// exists (pause / process-death recovery), else starts fresh.
    #[unsafe(no_mangle)]
    pub extern "system" fn Java_com_example_service_MdmNative_nativeStart<'local>(
        mut env: jni::EnvUnowned<'local>,
        _class: JClass<'local>,
        id: JString<'local>,
        url: JString<'local>,
        dest_path: JString<'local>,
        headers_json: JString<'local>,
        connections: jint,
        speed_limit_bps: jlong,
        request_cap_bytes: jlong,
        max_retries: jint,
    ) -> jstring {
        let out: String = env.with_env(|env| -> JniResult<String> {
            let headers = parse_headers(&text(env, &headers_json));
            Ok(match core() {
                Ok(c) => c.start(
                    &text(env, &id),
                    StartParams {
                        url: text(env, &url),
                        dest_path: PathBuf::from(text(env, &dest_path)),
                        headers,
                        connections: connections.max(1) as u32,
                        speed_limit_bps: speed_limit_bps.max(0) as u64,
                        request_cap_bytes: request_cap_bytes.max(0) as u64,
                        max_retries: max_retries.max(1) as u32,
                    },
                ),
                Err(e) => Err(e),
            }
            .unwrap_or_else(|e| e))
        })
        .resolve::<jni::errors::ThrowRuntimeExAndDefault>();
        env.with_env(|env| java(env, out))
            .resolve::<jni::errors::ThrowRuntimeExAndDefault>()
            .into_raw()
    }

    #[unsafe(no_mangle)]
    pub extern "system" fn Java_com_example_service_MdmNative_nativeSnapshot<'local>(
        mut env: jni::EnvUnowned<'local>,
        _class: JClass<'local>,
        id: JString<'local>,
    ) -> jstring {
        let out: String = env.with_env(|env| -> JniResult<String> {
            Ok(match core() {
                Ok(c) => c.snapshot_json(&text(env, &id)),
                Err(e) => e,
            })
        })
        .resolve::<jni::errors::ThrowRuntimeExAndDefault>();
        env.with_env(|env| java(env, out))
            .resolve::<jni::errors::ThrowRuntimeExAndDefault>()
            .into_raw()
    }

    #[unsafe(no_mangle)]
    pub extern "system" fn Java_com_example_service_MdmNative_nativeCancel<'local>(
        mut env: jni::EnvUnowned<'local>,
        _class: JClass<'local>,
        id: JString<'local>,
    ) {
        env.with_env(|env| -> JniResult<()> {
            if let Ok(c) = core() {
                c.cancel(&text(env, &id));
            }
            Ok(())
        })
        .resolve::<jni::errors::ThrowRuntimeExAndDefault>();
    }

    #[unsafe(no_mangle)]
    pub extern "system" fn Java_com_example_service_MdmNative_nativeSetSpeedLimit<'local>(
        mut env: jni::EnvUnowned<'local>,
        _class: JClass<'local>,
        id: JString<'local>,
        bps: jlong,
    ) {
        env.with_env(|env| -> JniResult<()> {
            if let Ok(c) = core() {
                c.set_speed_limit(&text(env, &id), bps.max(0) as u64);
            }
            Ok(())
        })
        .resolve::<jni::errors::ThrowRuntimeExAndDefault>();
    }

    #[unsafe(no_mangle)]
    pub extern "system" fn Java_com_example_service_MdmNative_nativeForget<'local>(
        mut env: jni::EnvUnowned<'local>,
        _class: JClass<'local>,
        id: JString<'local>,
    ) {
        env.with_env(|env| -> JniResult<()> {
            if let Ok(c) = core() {
                c.forget(&text(env, &id));
            }
            Ok(())
        })
        .resolve::<jni::errors::ThrowRuntimeExAndDefault>();
    }

    #[unsafe(no_mangle)]
    pub extern "system" fn Java_com_example_service_MdmNative_nativeEngineVersion<'local>(
        mut env: jni::EnvUnowned<'local>,
        _class: JClass<'local>,
    ) -> jstring {
        env.with_env(|env| {
            java(
                env,
                "mdm-engine 0.6.0-pre.1 (vendored @ d2fd45b)".to_string(),
            )
        })
        .resolve::<jni::errors::ThrowRuntimeExAndDefault>()
        .into_raw()
    }

    fn parse_headers(json: &str) -> Vec<(String, String)> {
        let Ok(value) = serde_json::from_str::<serde_json::Value>(json) else {
            return Vec::new();
        };
        let Some(map) = value.as_object() else {
            return Vec::new();
        };
        map.iter()
            .filter_map(|(k, v)| v.as_str().map(|s| (k.clone(), s.to_string())))
            .collect()
    }
}
