//! `SaveEngine`'s two native functions. Errors and panics reach Kotlin as exceptions.

use std::fmt;
use std::path::Path;
use std::sync::OnceLock;

use jni::EnvUnowned;
use jni::errors::ThrowRuntimeExAndDefault;
use jni::objects::{JClass, JObject, JString};

use crate::Saves;

static SAVES: OnceLock<Saves> = OnceLock::new();

#[unsafe(no_mangle)]
pub extern "system" fn Java_gg_hydralauncher_mobile_core_saves_SaveEngine_open<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
    context: JObject<'local>,
    data: JString<'local>,
    cache: JString<'local>,
) {
    env.with_env(|env| -> Result<(), Failure> {
        // Every TLS connection fails without it: Android itself checks the certificates.
        #[cfg(target_os = "android")]
        rustls_platform_verifier::android::init_with_env(env, context)?;
        #[cfg(not(target_os = "android"))]
        let _ = context;
        let (data, cache) = (data.try_to_string(env)?, cache.try_to_string(env)?);
        if SAVES.get().is_none() {
            let _ = SAVES.set(Saves::open(Path::new(&data), Path::new(&cache))?);
        }
        Ok(())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_gg_hydralauncher_mobile_core_saves_SaveEngine_sync<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
    request: JString<'local>,
) -> JString<'local> {
    env.with_env(|env| -> Result<JString<'local>, Failure> {
        let request = serde_json::from_str(&request.try_to_string(env)?)?;
        let saves = SAVES
            .get()
            .ok_or_else(|| Failure("open() comes first".into()))?;
        let reply = serde_json::to_string(&saves.sync(&request))?;
        Ok(env.new_string(reply)?)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[derive(Debug)]
struct Failure(String);

impl fmt::Display for Failure {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(&self.0)
    }
}

impl std::error::Error for Failure {}

impl From<jni::errors::Error> for Failure {
    fn from(error: jni::errors::Error) -> Self {
        Failure(error.to_string())
    }
}

impl From<serde_json::Error> for Failure {
    fn from(error: serde_json::Error) -> Self {
        Failure(error.to_string())
    }
}

impl From<hydra_cloud_save::Error> for Failure {
    fn from(error: hydra_cloud_save::Error) -> Self {
        Failure(error.to_string())
    }
}
