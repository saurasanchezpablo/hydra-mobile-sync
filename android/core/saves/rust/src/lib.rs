//! Keeps the saves of a game played on the phone in step with the PC, through a self-hosted Hydra
//! server.
//!
//! Where a game keeps its saves, what a snapshot holds and how two sides are merged is the desktop
//! launcher's own code (`desktop/`), so both read and write the same snapshots. This crate gives it
//! what it gets from the launcher on a PC, and adds what the phone needs: the access token never
//! reaches the disk, nothing outside the game's own folders is touched, and a restore cut short is
//! undone before the next sync.

mod jni_bridge;

use std::fs;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, PoisonError};
use std::time::Duration;

use hydra_cloud_save::merge::Direction;
use hydra_cloud_save::model::{ConflictResolution, GameId, SyncResult, SyncTrigger};
use hydra_cloud_save::{Ctx, Error, Result, analyze, context, launch, restore_plan, sync};
use hydra_core::api::HydraApi;
use hydra_core::self_hosted::{self, probe, subscription};
use hydra_db::{Db, keys};
use serde::{Deserialize, Serialize};
use serde_json::json;
use sha2::{Digest, Sha256};

/// The server can't be reached. The phone's saves stay as they are.
pub const OFFLINE: &str = "offline";
/// The server doesn't store this game's saves.
pub const UNSUPPORTED: &str = "unsupported";
/// The game hasn't been started yet, so it has no Windows folders to put saves in.
pub const NO_PREFIX: &str = "no_prefix";
/// A save would be read from or written to somewhere that isn't the game's.
pub const OUTSIDE: &str = "outside_game_folders";

/// The files the sync under way may replace, each with the hash of its new content.
const REPLACING: &str = "phoneFilesBeingReplaced";

/// The app only hands over a token that is still valid, and is the only one to renew it.
const NEVER_RENEW_SECONDS: f64 = 24.0 * 60.0 * 60.0;

#[derive(Clone, Copy, Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum Step {
    /// Brings the server's save over; never uploads.
    BeforeGame,
    /// Both ways.
    Sync,
    /// Ends a conflict with the phone's save.
    KeepPhone,
    /// Ends a conflict with the server's save.
    KeepServer,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Request {
    pub step: Step,
    pub server: String,
    pub access_token: String,
    pub shop: String,
    pub object_id: String,
    pub title: String,
    pub executable: String,
    /// The game's folder.
    pub folder: String,
    /// The Wine prefix the game runs in.
    pub prefix: String,
}

/// `action` and `state` are the desktop's words for what happened and how both sides stand now;
/// with an `error` nothing is known to have changed.
#[derive(Clone, Debug, Default, PartialEq, Serialize)]
pub struct Reply {
    pub action: Option<&'static str>,
    pub state: Option<&'static str>,
    pub error: Option<String>,
}

pub struct Saves {
    ctx: Arc<Ctx>,
    /// The server and the account are the same for the whole process, so one sync at a time.
    running: Mutex<()>,
}

impl Saves {
    /// `data` keeps what was last in step with the server; `cache` holds downloads until they're checked.
    pub fn open(data: &Path, cache: &Path) -> Result<Saves> {
        probe::ensure_crypto_provider();
        let client = reqwest::blocking::Client::builder()
            .timeout(Duration::from_secs(30))
            .build()
            .map_err(|error| Error::new(error.to_string()))?;
        let ctx = |api: &Arc<HydraApi>, db: &Arc<Db>| Ctx {
            db: db.clone(),
            api: api.clone(),
            user_data: data.to_path_buf(),
            temp_dir: cache.to_path_buf(),
            // the app never syncs a game that is running
            is_game_running: Box::new(|_| false),
            emit: Box::new(|_| {}),
        };
        let db = Arc::new(Db::open(data.join("db"))?);
        // The game can read the app's files, so the session gets a database of its own in memory.
        let api = Arc::new(HydraApi::new(Arc::new(Db::in_memory()?), client));
        // the save rules are fetched through the process-wide one
        hydra_cloud_save::init(ctx(&api, &db));
        Ok(Saves {
            ctx: Arc::new(ctx(&api, &db)),
            running: Mutex::new(()),
        })
    }

    pub fn sync(&self, request: &Request) -> Reply {
        let _one = self.running.lock().unwrap_or_else(PoisonError::into_inner);
        let result = self.run(request);
        self.ctx.api.clear_session();
        match result {
            Ok(result) => Reply {
                action: Some(result.action.as_str()),
                state: Some(result.final_state.as_str()),
                error: None,
            },
            Err(error) => Reply {
                error: Some(error_code(&error)),
                ..Reply::default()
            },
        }
    }

    fn run(&self, request: &Request) -> Result<SyncResult> {
        // before anything that needs a connection: the game starts without one too
        self.undo_unfinished_restore()?;
        self.connect(request)?;
        let game = GameId::new(&request.shop, &request.object_id);
        if !hydra_core::self_hosted::cloud_saves::supports_v2(&game.shop, false) {
            return Err(Error::new(UNSUPPORTED));
        }
        if !launch::prefix_ready_for_restore(&request.prefix) {
            return Err(Error::new(NO_PREFIX));
        }
        self.ctx.put_game(
            &game,
            &json!({
                "title": request.title,
                "shop": request.shop,
                "objectId": request.object_id,
                "isDeleted": false,
                "executablePath": request.executable,
                "winePrefixPath": request.prefix,
            }),
        )?;
        let replacing = self.check_folders(&game, request).map_err(offline_or)?;
        self.ctx.db.put(REPLACING, &replacing)?;
        let result = self.sync_step(&game, request.step).map_err(offline_or);
        self.undo_unfinished_restore()?;
        result
    }

    fn sync_step(&self, game: &GameId, step: Step) -> Result<SyncResult> {
        let ctx = &self.ctx;
        match step {
            Step::BeforeGame => {
                sync::sync_game(ctx, game, SyncTrigger::PreLaunch, None, None, None)
            }
            Step::Sync => sync::sync_game(ctx, game, SyncTrigger::Manual, None, None, None),
            Step::KeepPhone => {
                sync::resolve_conflict(ctx, game, ConflictResolution::KeepLocal, None)
            }
            Step::KeepServer => {
                sync::resolve_conflict(ctx, game, ConflictResolution::KeepRemote, None)
            }
        }
    }

    /// Points the engine at the server, as the account the token belongs to.
    fn connect(&self, request: &Request) -> Result<()> {
        let ctx = &self.ctx;
        self_hosted::set_url(&ctx.db, Some(&request.server)).map_err(Error::new)?;
        if !reachable() {
            return Err(Error::new(OFFLINE));
        }
        ctx.api
            .sign_in(&request.access_token, "", NEVER_RENEW_SECONDS);
        let user = ctx
            .api
            .auth_context()
            .ok_or_else(|| Error::new("user not logged in"))?;
        // A server stands in for the subscription, as on the desktop.
        let mut me = json!({ "id": user.user_id, "subscription": null });
        subscription::inject(&mut me);
        ctx.db.put(keys::USER, &me)?;
        Ok(())
    }

    /// Looks at every file a sync would read, write or delete before it starts. The engine only
    /// follows the save rules it knows and keeps to each rule's folder; this also refuses a rule,
    /// or a link inside that folder, that leads out of the game's own folders. Returns the files
    /// that differ from the server's, with the server's hashes.
    fn check_folders(&self, game: &GameId, request: &Request) -> Result<Vec<(PathBuf, String)>> {
        let ctx = &self.ctx;
        let prefix = Path::new(&request.prefix);
        let allowed: Vec<PathBuf> = [
            prefix.to_path_buf(),
            // the player keeps C:\users next to the prefix and links it in
            prefix.join("drive_c/users"),
            PathBuf::from(&request.folder),
        ]
        .iter()
        .filter_map(|folder| folder.canonicalize().ok())
        .collect();
        let is_inside = |path: &Path| {
            real_path(path)
                .is_some_and(|path| allowed.iter().any(|folder| path.starts_with(folder)))
        };

        let context = context::game_context(ctx, game, None)?;
        let analysis = analyze::analyze(
            ctx,
            game,
            Some(&context),
            Direction::Bidirectional,
            Default::default(),
        )?;
        let targets = match &analysis.remote_manifest {
            Some(manifest) => {
                restore_plan::resolve_targets(
                    ctx,
                    manifest,
                    Some(&context.path_context),
                    None,
                    None,
                )?
                .actions
            }
            None => Vec::new(),
        };
        let local = analysis.local.source_files.iter();
        if !targets
            .iter()
            .map(|target| Path::new(&target.target_path))
            .chain(local.map(|file| Path::new(&file.absolute_path)))
            .all(is_inside)
        {
            return Err(Error::new(OUTSIDE));
        }
        Ok(targets
            .into_iter()
            .filter(|target| target.action != "skip-identical")
            .map(|target| (target.target_path.into(), target.file.hash))
            .collect())
    }

    /// A restore first writes every new file next to its place, then moves each old one aside and
    /// the new one in, and removes the old ones at the end. If the app was killed before the last
    /// new file was in, this puts all the old ones back, so the game never finds a mix. A file the
    /// game has written since then stays. The engine only looks after a file when it restores that
    /// same one again.
    fn undo_unfinished_restore(&self) -> Result<()> {
        let db = &self.ctx.db;
        let replacing: Vec<(PathBuf, String)> = db.get(REPLACING).unwrap_or_default();
        let files: Vec<_> = replacing
            .iter()
            .filter_map(|(file, hash)| {
                // the engine's names (`cloud_save/restore/artifacts.rs`)
                let id = Sha256::digest(real_path(file)?.to_string_lossy().as_bytes());
                let aside = |kind| file.with_file_name(format!(".hydra-restore-{id:x}-{kind}"));
                Some((file, hash, aside("stage"), aside("backup")))
            })
            .collect();
        let unfinished = files.iter().any(|(_, _, new, _)| new.exists());
        for (file, hash, _, old) in files.iter().filter(|(.., old)| old.exists()) {
            // when it can't be read, stop with the old one still there
            let is_new = || Ok(format!("{:x}", Sha256::digest(fs::read(file)?)) == **hash);
            if !file.exists() || (unfinished && is_new().map_err(storage)?) {
                fs::rename(old, file).map_err(storage)?;
            } else {
                fs::remove_file(old).map_err(storage)?;
            }
        }
        // last, because they are what says that it isn't finished
        for (_, _, new, _) in files.iter().filter(|(_, _, new, _)| new.exists()) {
            fs::remove_file(new).map_err(storage)?;
        }
        Ok(db.delete(REPLACING)?)
    }
}

fn storage(error: std::io::Error) -> Error {
    Error::new(error.to_string())
}

/// Not every error of the engine says that the connection was lost.
fn offline_or(error: Error) -> Error {
    if error.message != OUTSIDE && (error.transport || !reachable()) {
        Error::new(OFFLINE)
    } else {
        error
    }
}

/// Asks the server for its features; false when it doesn't answer as a working server.
fn reachable() -> bool {
    self_hosted::refresh(&probe::client());
    self_hosted::status().error.is_none()
}

fn error_code(error: &Error) -> String {
    if [OFFLINE, UNSUPPORTED, NO_PREFIX, OUTSIDE].contains(&error.message.as_str()) {
        return error.message.clone();
    }
    error
        .code()
        .or_else(|| error.status.map(|status| format!("http_{status}")))
        .unwrap_or_else(|| "failed".into())
}

/// `path` with every link followed, also when its last parts don't exist yet; none when a link
/// leads nowhere.
fn real_path(path: &Path) -> Option<PathBuf> {
    if let Ok(real) = path.canonicalize() {
        return Some(real);
    }
    if path.is_symlink() {
        return None;
    }
    Some(real_path(path.parent()?)?.join(path.file_name()?))
}
