//! Keeps the saves of a game played on the phone in step with the PC, through a self-hosted Hydra
//! server.
//!
//! Where a game keeps its saves, what a snapshot holds and how two sides are merged is the desktop
//! launcher's own code (`desktop/`), so both read and write the same snapshots. This crate gives it
//! what it gets from the launcher on a PC, and adds what the phone needs: the access token never
//! reaches the disk, nothing outside the game's own folders is touched, a restore cut short is
//! undone before the next sync, and a save missing on one side only counts as deleted when it's
//! sure that it was.

mod jni_bridge;

use std::collections::HashSet;
use std::fs::{self, File};
use std::io;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, PoisonError};
use std::time::Duration;

use hydra_cloud_save::analyze::{self, Analysis};
use hydra_cloud_save::merge::Direction;
use hydra_cloud_save::model::{
    CloudSaveState, ConflictResolution, FileIdentity, GameId, RemoteSnapshotSummary, SyncAction,
    SyncAnchor, SyncResult, SyncTrigger,
};
use hydra_cloud_save::{
    Ctx, Error, Result, anchors, context, contract, launch, restore_plan, sync,
};
use hydra_core::api::HydraApi;
use hydra_core::self_hosted::{self, probe, subscription};
use hydra_db::{Db, keys};
use serde::{Deserialize, Serialize};
use serde_json::json;
use sha2::{Digest, Sha256};

/// The server can't be reached. The phone's saves stay as they are.
pub const OFFLINE: &str = "offline";
/// There is no server or nobody is signed in, or the server doesn't store this game's saves.
pub const UNSUPPORTED: &str = "unsupported";
/// The game hasn't been started yet, so it has no Windows folders to put saves in.
pub const NO_PREFIX: &str = "no_prefix";
/// A save would be read from or written to somewhere that isn't the game's.
pub const OUTSIDE: &str = "outside_game_folders";

/// By game, the files the sync under way may replace, each with the hash of its new content.
const REPLACING: &str = "phone-files-being-replaced";

/// The app only hands over a token that is still valid, and is the only one to renew it.
const NEVER_RENEW_SECONDS: f64 = 24.0 * 60.0 * 60.0;

#[derive(Clone, Copy, Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum Step {
    /// Brings the server's save over; never uploads.
    BeforeGame,
    /// Both ways. A save missing on the phone only counts as deleted in the game right after a
    /// `BeforeGame` that went well; otherwise it comes back.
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
    /// Without a server or a token (both empty then), only a restore cut short is undone.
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
#[serde(rename_all = "camelCase")]
pub struct Reply {
    pub action: Option<&'static str>,
    pub state: Option<&'static str>,
    pub error: Option<String>,
    /// In a conflict, when each side's save last changed: the date of its newest file, so not when
    /// it was uploaded.
    pub phone_changed_at: Option<String>,
    pub server_changed_at: Option<String>,
}

pub struct Saves {
    ctx: Arc<Ctx>,
    /// The games started in step with the server and not synced since. Held during a sync: the
    /// server and the account are the same for the whole process, so one at a time.
    started_in_step: Mutex<HashSet<GameId>>,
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
            started_in_step: Mutex::default(),
        })
    }

    pub fn sync(&self, request: &Request) -> Reply {
        let mut in_step = self
            .started_in_step
            .lock()
            .unwrap_or_else(PoisonError::into_inner);
        let game = GameId::new(&request.shop, &request.object_id);
        let started_in_step = in_step.remove(&game);
        let result = self.run(request, &game, started_in_step);
        self.ctx.api.clear_session();
        match result {
            Ok((analysis, result)) => {
                let conflict = result.action == SyncAction::Conflict;
                // when the desktop, too, lets a game upload afterwards
                if matches!(request.step, Step::BeforeGame)
                    && !conflict
                    && result.final_state != CloudSaveState::Partial
                {
                    in_step.insert(game);
                }
                let on_phone = analysis.local.source_files.iter();
                let on_phone = newest(on_phone.map(|file| &file.last_modified_at));
                let on_server = analysis.remote_manifest.iter().flat_map(|save| &save.files);
                let on_server = newest(on_server.map(|file| &file.last_modified_at));
                Reply {
                    action: Some(result.action.as_str()),
                    state: Some(result.final_state.as_str()),
                    error: None,
                    phone_changed_at: on_phone.filter(|_| conflict),
                    server_changed_at: on_server.filter(|_| conflict),
                }
            }
            Err(error) => Reply {
                error: Some(error_code(&error)),
                ..Reply::default()
            },
        }
    }

    fn run(
        &self,
        request: &Request,
        game: &GameId,
        started_in_step: bool,
    ) -> Result<(Analysis, SyncResult)> {
        let ctx = &self.ctx;
        // before anything that needs a server or a connection: the game starts without them too
        self.undo_unfinished_restore(game)?;
        self.connect(request)?;
        if !hydra_core::self_hosted::cloud_saves::supports_v2(&game.shop, false) {
            return Err(Error::new(UNSUPPORTED));
        }
        if !launch::prefix_ready_for_restore(&request.prefix) {
            return Err(Error::new(NO_PREFIX));
        }
        ctx.put_game(
            game,
            &json!({
                "title": request.title,
                "shop": request.shop,
                "objectId": request.object_id,
                "isDeleted": false,
                "executablePath": request.executable,
                "winePrefixPath": request.prefix,
            }),
        )?;
        let analysis = self.analyze(game).map_err(offline_or)?;
        let replacing = self.check_folders(&analysis, request).map_err(offline_or)?;
        self.correct_last_sync(game, &analysis, started_in_step)?;
        ctx.db.put_in(REPLACING, &game.level_key(), &replacing)?;
        let result = self.sync_step(game, request.step).map_err(offline_or);
        self.undo_unfinished_restore(game)?;
        Ok((analysis, result?))
    }

    fn analyze(&self, game: &GameId) -> Result<Analysis> {
        let context = context::game_context(&self.ctx, game, None)?;
        analyze::analyze(
            &self.ctx,
            game,
            Some(&context),
            Direction::Bidirectional,
            Default::default(),
        )
    }

    /// The engine deletes a save that was there at the last sync and is gone from one side now,
    /// whichever side is kept. This leaves only what really was deleted: the server has to be the
    /// one of the last sync, and the phone has to have had the save when the game started.
    fn correct_last_sync(
        &self,
        game: &GameId,
        analysis: &Analysis,
        started_in_step: bool,
    ) -> Result<()> {
        let Some(last) = &analysis.anchor else {
            return Ok(());
        };
        if !still_has(analysis.active_remote_snapshot.as_ref(), last) {
            return anchors::clear(&self.ctx, game);
        }
        if started_in_step {
            return Ok(());
        }
        let here: HashSet<_> = analysis.local.files.iter().map(|f| f.file_key()).collect();
        let all = last.entries.iter().map(|file| file.file_key());
        let mut last = last.clone();
        // the engine's own list of files that are on the server and didn't reach this side yet
        last.unresolved_remote_entry_ids
            .extend(all.filter(|file| !here.contains(file)));
        anchors::save(&self.ctx, game, &analysis.environment_id, last)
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
        if request.server.is_empty() || request.access_token.is_empty() {
            return Err(Error::new(UNSUPPORTED));
        }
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
    fn check_folders(
        &self,
        analysis: &Analysis,
        request: &Request,
    ) -> Result<Vec<(PathBuf, String)>> {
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

        let targets = match &analysis.remote_manifest {
            Some(manifest) => {
                restore_plan::resolve_targets(
                    &self.ctx,
                    manifest,
                    Some(&analysis.context.path_context),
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
    /// new file was in, this puts all the old ones back and takes out the ones the phone didn't
    /// have, so the game never finds a mix. A file the game has written since then stays. The
    /// engine only looks after a file when it restores that same one again.
    fn undo_unfinished_restore(&self, game: &GameId) -> Result<()> {
        let db = &self.ctx.db;
        let key = game.level_key();
        let replacing: Vec<(PathBuf, String)> = db.get_in(REPLACING, &key).unwrap_or_default();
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
        for (file, hash, _, old) in &files {
            // when it can't be read, stop with the old one still there
            let undo = !file.exists() || (unfinished && sha256(file).map_err(storage)? == **hash);
            if old.exists() && undo {
                fs::rename(old, file).map_err(storage)?;
            } else if old.exists() {
                fs::remove_file(old).map_err(storage)?;
            } else if undo && file.exists() {
                fs::remove_file(file).map_err(storage)?;
            }
        }
        // last, because they are what says that it isn't finished
        for (_, _, new, _) in files.iter().filter(|(_, _, new, _)| new.exists()) {
            fs::remove_file(new).map_err(storage)?;
        }
        Ok(db.delete_in(REPLACING, &key)?)
    }
}

/// Whether the server's save goes on from the last sync. On one server a game's save keeps its id
/// and its version only goes up. A new or emptied server has none or another one. An old backup of
/// it has an earlier version, or the same one with other content once a PC has uploaded to it; when
/// PCs have taken it past the last sync's version, nothing tells it apart anymore.
fn still_has(save: Option<&RemoteSnapshotSummary>, last: &SyncAnchor) -> bool {
    save.is_some_and(|save| {
        let same =
            save.version == last.base_version && save.aggregate_hash == last.base_aggregate_hash;
        save.id == last.base_snapshot_id && (same || save.version > last.base_version)
    })
}

/// As text the dates can't be compared: a PC may write them in another form.
fn newest<'a>(dates: impl Iterator<Item = &'a String>) -> Option<String> {
    dates
        .max_by_key(|date| contract::parse_date_ms(date))
        .cloned()
}

fn sha256(file: &Path) -> io::Result<String> {
    let mut hash = Sha256::new();
    io::copy(&mut File::open(file)?, &mut hash)?;
    Ok(format!("{:x}", hash.finalize()))
}

fn storage(error: io::Error) -> Error {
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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_reply_has_the_names_the_app_reads() {
        let reply = serde_json::to_value(Reply::default()).unwrap();
        let none = serde_json::Value::Null;
        assert_eq!(
            reply,
            json!({
                "action": none, "state": none, "error": none,
                "phoneChangedAt": none, "serverChangedAt": none,
            })
        );
    }

    #[test]
    fn the_newest_date_is_found_in_any_form() {
        let dates = [
            "2026-12-21T09:00:00.000000000Z",
            "2026-12-21T12:00:00+05:00",
            "2026-12-20T23:00:00.000Z",
        ]
        .map(String::from);
        assert_eq!(newest(dates.iter()).as_ref(), Some(&dates[0]));
        assert_eq!(newest([].iter()), None);
    }

    #[test]
    fn only_a_save_that_goes_on_from_the_last_sync_counts() {
        let last = anchors::new_anchor("pc", "a", 5, "five", Vec::new(), Vec::new());
        let save = |id: &str, version, content: &str| RemoteSnapshotSummary {
            id: id.into(),
            version,
            created_at: String::new(),
            updated_at: String::new(),
            file_count: 0,
            total_size_bytes: 0,
            aggregate_hash: content.into(),
        };
        assert!(still_has(Some(&save("a", 5, "five")), &last));
        assert!(still_has(Some(&save("a", 6, "six")), &last));
        // an old backup, also after a PC has uploaded to it
        assert!(!still_has(Some(&save("a", 4, "four")), &last));
        assert!(!still_has(Some(&save("a", 5, "another five")), &last));
        // another server, an empty one
        assert!(!still_has(Some(&save("b", 5, "five")), &last));
        assert!(!still_has(None, &last));
    }
}
