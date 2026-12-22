//! A PC and a phone with the same game, and the connection both have to the server.

// locations.rs needs only part of it
#![allow(dead_code)]

use std::collections::BTreeMap;
use std::fs;
use std::io::{Read, Write};
use std::net::{Shutdown, TcpListener, TcpStream};
use std::os::unix::fs::symlink;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicI64, AtomicU32, Ordering::SeqCst};
use std::sync::{Arc, Mutex};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use base64::Engine;
use hydra_cloud_save::context::game_context;
use hydra_cloud_save::launch::{self, PreLaunch, PreparedPrefix};
use hydra_cloud_save::model::{GameId, RestoreManifest, SnapshotRef};
use hydra_cloud_save::{Ctx, actions, anchors, automatic, remote, snapshot};
use hydra_core::api::HydraApi;
use hydra_core::self_hosted::{self, probe, subscription};
use hydra_db::{Db, keys};
use hydra_saves::{Reply, Request, Saves, Step};
use serde_json::json;

/// Where a game saves, with one save in each place.
pub struct Game {
    pub id: String,
    pub rules: Vec<serde_json::Value>,
}

impl Game {
    /// Each test has a game of its own: the engine remembers a game's rules for the whole process.
    pub fn new(rules: &[&str]) -> Game {
        static NEXT: AtomicU32 = AtomicU32::new(0);
        Game {
            id: format!("{}{}", std::process::id(), NEXT.fetch_add(1, SeqCst)),
            rules: rules
                .iter()
                .map(|path| json!({ "path": path, "tags": ["save"], "when": [] }))
                .collect(),
        }
    }

    /// Leaves the rules where the engine keeps the ones it got from Hydra, in its own format.
    pub fn keep_rules(&self, data: &Path) {
        let now = SystemTime::now().duration_since(UNIX_EPOCH).unwrap();
        let rules = json!({
            "version": 1,
            "fetchedAt": now.as_millis() as u64,
            "document": {
                "formatVersion": 1,
                "shop": "steam",
                "objectId": self.id,
                "revision": "test",
                "files": self.rules,
            },
        });
        write(
            &data.join(format!("cloud-save-rules/steam/{}.json", self.id)),
            rules.to_string(),
        );
    }
}

pub fn write(path: &Path, content: impl AsRef<[u8]>) {
    fs::create_dir_all(path.parent().unwrap()).unwrap();
    fs::write(path, content).unwrap();
}

/// The folders a game runs in. `users` is `C:\users`.
pub struct Machine {
    pub root: PathBuf,
    pub prefix: PathBuf,
    pub users: PathBuf,
    pub folder: PathBuf,
    pub exe: PathBuf,
}

impl Machine {
    /// A usual Wine prefix.
    pub fn pc(root: PathBuf) -> Machine {
        let users = root.join("prefix/drive_c/users");
        let pc = Machine::new(root.clone(), root.join("prefix"), users);
        write(
            &pc.prefix.join("user.reg"),
            "WINE REGISTRY Version 2\n\n[Volatile Environment] 1\n\"USERPROFILE\"=\"C:\\\\users\\\\steamuser\"\n",
        );
        pc
    }

    /// The phone's player keeps `C:\users` out of the prefix, so it outlives it, and its registry
    /// doesn't say whose folder in there is the user's.
    pub fn phone(root: PathBuf) -> Machine {
        let users = root.join("userdata/g1");
        fs::create_dir_all(&users).unwrap();
        fs::create_dir_all(root.join("prefixes/g1/drive_c")).unwrap();
        symlink(
            "../../../userdata/g1",
            root.join("prefixes/g1/drive_c/users"),
        )
        .unwrap();
        Machine::new(root.clone(), root.join("prefixes/g1"), users)
    }

    fn new(root: PathBuf, prefix: PathBuf, users: PathBuf) -> Machine {
        for registry in ["system.reg", "user.reg", "userdef.reg"] {
            write(&prefix.join(registry), "WINE REGISTRY Version 2\n");
        }
        fs::create_dir_all(prefix.join("dosdevices")).unwrap();
        fs::create_dir_all(prefix.join("drive_c/windows")).unwrap();
        symlink("../drive_c", prefix.join("dosdevices/c:")).unwrap();
        for folder in [
            "steamuser/AppData/Roaming",
            "steamuser/AppData/Local",
            "steamuser/AppData/LocalLow",
            "steamuser/Documents",
            "steamuser/Saved Games",
            "Public",
        ] {
            fs::create_dir_all(users.join(folder)).unwrap();
        }
        let folder = root.join("Games/My Game");
        let exe = folder.join("game.exe");
        write(&exe, "MZ");
        Machine {
            root,
            prefix,
            users,
            folder,
            exe,
        }
    }

    pub fn home(&self) -> PathBuf {
        self.users.join("steamuser")
    }

    /// Every file under the folders a game can save in, by its place in them.
    pub fn files(&self) -> BTreeMap<String, String> {
        let mut files = BTreeMap::new();
        for (name, folder) in [("users", &self.users), ("game", &self.folder)] {
            list(folder, name, &mut files);
        }
        files.remove("game/game.exe");
        files
    }
}

fn list(folder: &Path, name: &str, files: &mut BTreeMap<String, String>) {
    // a deleted game has no folder
    for entry in fs::read_dir(folder).into_iter().flatten() {
        let entry = entry.unwrap();
        let name = format!("{name}/{}", entry.file_name().to_string_lossy());
        let path = entry.path();
        if path.is_dir() {
            list(&path, &name, files);
        } else if let Ok(content) = fs::read(&path) {
            files.insert(name, String::from_utf8_lossy(&content).into_owned());
        }
    }
}

pub struct Account {
    pub root: PathBuf,
    pub token: String,
    user_id: String,
}

impl Account {
    pub fn new(test: &str) -> Account {
        let now = SystemTime::now().duration_since(UNIX_EPOCH).unwrap();
        let user_id = format!("{test}-{}-{}", std::process::id(), now.as_nanos());
        let encode = |json: String| base64::prelude::BASE64_URL_SAFE_NO_PAD.encode(json);
        Account {
            root: std::env::temp_dir().join("hydra-saves").join(&user_id),
            token: format!(
                "{}.{}.signature",
                encode(json!({ "alg": "none" }).to_string()),
                encode(json!({ "userId": user_id }).to_string())
            ),
            user_id,
        }
    }
}

impl Drop for Account {
    fn drop(&mut self) {
        if !std::thread::panicking() {
            let _ = fs::remove_dir_all(&self.root);
        }
    }
}

/// What the desktop launcher keeps in `data`, with the game in its library.
fn launcher(machine: &Machine, data: &Path, game: &Game) -> (Ctx, GameId) {
    game.keep_rules(data);
    probe::ensure_crypto_provider();
    let db = Arc::new(Db::open(data.join("db")).unwrap());
    let ctx = Ctx {
        api: Arc::new(HydraApi::new(db.clone(), reqwest::blocking::Client::new())),
        db,
        user_data: data.to_path_buf(),
        temp_dir: data.join("temp"),
        is_game_running: Box::new(|_| false),
        emit: Box::new(|_| {}),
    };
    let id = GameId::new("steam", &game.id);
    ctx.put_game(
        &id,
        &json!({
            "title": "My Game", "shop": "steam", "objectId": game.id, "isDeleted": false,
            "executablePath": machine.exe, "winePrefixPath": machine.prefix,
        }),
    )
    .unwrap();
    (ctx, id)
}

/// The desktop launcher's own code, called as the launcher does around a game.
pub struct Pc {
    pub machine: Machine,
    pub ctx: Ctx,
    pub game: GameId,
}

impl Pc {
    pub fn new(account: &Account, game: &Game) -> Pc {
        let machine = Machine::pc(account.root.join("pc"));
        let (ctx, id) = launcher(&machine, &account.root.join("pc-data"), game);
        ctx.api.sign_in(&account.token, "refresh", 3600.0);
        let mut me = json!({ "id": account.user_id, "subscription": null });
        subscription::inject(&mut me);
        ctx.db.put(keys::USER, &me).unwrap();
        Pc {
            machine,
            ctx,
            game: id,
        }
    }

    /// Restores, starts the game, plays and uploads. Fails if the launcher wouldn't start the game.
    pub fn play(&self, save: impl FnOnce(&Machine)) {
        self.start();
        save(&self.machine);
        let uploaded = automatic::run_post_exit(&self.ctx, &self.game).expect("the PC uploads");
        assert_eq!(uploaded.final_state.as_str(), "synced");
    }

    pub fn start(&self) {
        connect(&self.ctx.db);
        let prepared = PreparedPrefix {
            wine_prefix_path: Some(self.machine.prefix.to_string_lossy().into_owned()),
            ..Default::default()
        };
        let exe = self.machine.exe.to_string_lossy();
        let before = launch::before_launch_prepared(&self.ctx, &self.game, &exe, &prepared);
        assert_eq!(before, PreLaunch::Proceed);
    }

    /// What someone does in the launcher when it doesn't know where a game saves.
    pub fn add_save_folder(&self, folder: &Path) {
        connect(&self.ctx.db);
        actions::add_custom_path(&self.ctx, &self.game, &folder.to_string_lossy()).unwrap();
    }

    /// Leaves the server as if it had been installed again, for this game and this PC.
    pub fn empty_server(&self) {
        connect(&self.ctx.db);
        actions::delete_remote_snapshots(&self.ctx, &self.game).unwrap();
        anchors::clear(&self.ctx, &self.game).unwrap();
    }

    /// The snapshot the server has now.
    pub fn snapshot(&self) -> RestoreManifest {
        remote::restore_manifest(&self.ctx, &self.latest()).unwrap()
    }

    fn latest(&self) -> SnapshotRef {
        SnapshotRef::from(&remote::list_snapshots(&self.ctx, &self.game).unwrap()[0])
    }

    /// The hash of the server's snapshot, now and with `to` for the path `from`.
    pub fn hashes(&self, from: &str, to: &str) -> (String, String) {
        let mut snapshot = self.snapshot();
        for file in &mut snapshot.files {
            for path in [&mut file.raw_path, &mut file.relative_path] {
                if path == from {
                    *path = to.into();
                }
            }
        }
        let changed = snapshot::aggregate_hash(&snapshot.variants, &snapshot.files).unwrap();
        (self.latest().aggregate_hash, changed)
    }
}

fn connect(db: &Db) {
    self_hosted::set_url(db, Some(&server_url())).unwrap();
    self_hosted::refresh(&probe::client());
    assert!(
        self_hosted::has_capabilities(),
        "{:?}",
        self_hosted::status()
    );
}

pub struct Phone {
    pub machine: Machine,
    pub saves: Saves,
    pub request: Request,
}

impl Phone {
    pub fn new(account: &Account, game: &Game) -> Phone {
        Phone::at(
            Machine::phone(account.root.join("phone")),
            &account.root,
            &account.token,
            game,
        )
    }

    pub fn at(machine: Machine, root: &Path, token: &str, game: &Game) -> Phone {
        let data = root.join("phone-data");
        game.keep_rules(&data);
        let text = |path: &Path| path.to_string_lossy().into_owned();
        Phone {
            saves: Saves::open(&data, &root.join("phone-cache")).unwrap(),
            request: Request {
                step: Step::Sync,
                server: server_url(),
                access_token: token.to_string(),
                shop: "steam".into(),
                object_id: game.id.clone(),
                title: "My Game".into(),
                executable: text(&machine.exe),
                folder: text(&machine.folder),
                prefix: text(&machine.prefix),
            },
            machine,
        }
    }

    pub fn sync(&self, step: Step) -> Reply {
        self.saves.sync(&Request {
            step,
            ..self.request.clone()
        })
    }
}

pub fn done(action: &'static str, state: &'static str) -> Reply {
    Reply {
        action: Some(action),
        state: Some(state),
        ..Reply::default()
    }
}

/// Nothing was done, and the reply says when each side last changed.
pub fn assert_conflict(reply: Reply) {
    let dates = [&reply.phone_changed_at, &reply.server_changed_at];
    assert!(dates.iter().all(|date| date.is_some()), "{reply:?}");
    assert_eq!(
        (reply.action, reply.state),
        (Some("conflict"), Some("conflict"))
    );
}

pub fn failed(error: &str) -> Reply {
    Reply {
        error: Some(error.into()),
        ..Reply::default()
    }
}

/// What a scan of the game's saves finds, without a server: raw path, path in it, and the variant.
pub fn scan(machine: &Machine, game: &Game) -> (Vec<(String, String, String)>, String) {
    let (ctx, id) = launcher(machine, &machine.root.join("scan-data"), game);
    ctx.db.put(keys::USER, &json!({ "id": "scan" })).unwrap();
    let context = game_context(&ctx, &id, None).unwrap();
    let found = snapshot::build(&ctx, &id, &context, None, &[], None).unwrap();
    let files = found
        .files
        .iter()
        .map(|file| {
            let variant = found
                .variants
                .iter()
                .find(|variant| variant.variant_id == file.variant_id)
                .unwrap();
            (
                file.raw_path.clone(),
                file.relative_path.clone(),
                variant
                    .steam_id64
                    .clone()
                    .or(variant.concrete_folder_id.clone())
                    .unwrap_or_default(),
            )
        })
        .collect();
    (files, found.aggregate_hash)
}

pub fn server_url() -> String {
    std::env::var("HYDRA_E2E_SERVER").expect("run test.sh, which starts a server")
}

fn json_text(text: &str) -> Vec<u8> {
    serde_json::to_vec(text).unwrap()
}

/// The way from both machines to the server, which the server also puts in its download links.
/// It can lose the connection, or change what the server says.
pub struct Connection {
    /// How many more bytes from the server get through.
    budget: AtomicI64,
    swaps: Mutex<Vec<(Vec<u8>, Vec<u8>)>>,
    swapped: AtomicU32,
    open: Mutex<Vec<TcpStream>>,
}

impl Connection {
    pub fn start() -> &'static Connection {
        static ONE: std::sync::OnceLock<&'static Connection> = std::sync::OnceLock::new();
        let connection = ONE.get_or_init(|| {
            let connection: &'static Connection = Box::leak(Box::new(Connection {
                budget: AtomicI64::new(i64::MAX),
                swaps: Mutex::new(Vec::new()),
                swapped: AtomicU32::new(0),
                open: Mutex::new(Vec::new()),
            }));
            let address = server_url().replace("http://", "");
            let upstream = std::env::var("HYDRA_E2E_UPSTREAM").unwrap();
            let listener = TcpListener::bind(address).unwrap();
            std::thread::spawn(move || {
                for client in listener.incoming().flatten() {
                    if connection.budget.load(SeqCst) > 0 {
                        connection.carry(client, TcpStream::connect(&upstream).unwrap());
                    }
                }
            });
            connection
        });
        // the test before may have left it lost
        connection.restore();
        connection
    }

    fn carry(&'static self, client: TcpStream, server: TcpStream) {
        let both = [client.try_clone().unwrap(), server.try_clone().unwrap()];
        self.open.lock().unwrap().extend(both);
        let (mut from, mut to) = (client.try_clone().unwrap(), server.try_clone().unwrap());
        std::thread::spawn(move || {
            let _ = std::io::copy(&mut from, &mut to);
            let _ = to.shutdown(Shutdown::Write);
        });
        std::thread::spawn(move || {
            let (mut server, mut client) = (server, client);
            let mut buffer = [0; 16 * 1024];
            while let Ok(read @ 1..) = server.read(&mut buffer) {
                if self.budget.fetch_sub(read as i64, SeqCst) < read as i64 {
                    self.lose();
                    return;
                }
                let bytes = self.changed(&buffer[..read]);
                if client.write_all(&bytes).is_err() {
                    break;
                }
            }
            let _ = client.shutdown(Shutdown::Both);
        });
    }

    fn changed(&self, bytes: &[u8]) -> Vec<u8> {
        let mut bytes = bytes.to_vec();
        for (from, to) in &*self.swaps.lock().unwrap() {
            while let Some(at) = bytes.windows(from.len()).position(|part| part == from) {
                bytes[at..at + from.len()].copy_from_slice(to);
                self.swapped.fetch_add(1, SeqCst);
            }
        }
        bytes
    }

    pub fn lose(&self) {
        self.budget.store(0, SeqCst);
        for stream in self.open.lock().unwrap().drain(..) {
            let _ = stream.shutdown(Shutdown::Both);
        }
    }

    pub fn lose_after(&self, bytes: i64) {
        self.budget.store(bytes, SeqCst);
    }

    pub fn is_lost(&self) -> bool {
        self.budget.load(SeqCst) <= 0
    }

    pub fn restore(&self) {
        self.budget.store(i64::MAX, SeqCst);
        self.swaps.lock().unwrap().clear();
        std::thread::sleep(Duration::from_millis(20));
    }

    /// From now on the server says the second where it said the first.
    pub fn say_instead(&self, swaps: &[(&str, &str)]) {
        let swaps: Vec<_> = swaps
            .iter()
            .map(|(from, to)| (json_text(from), json_text(to)))
            .collect();
        for (from, to) in &swaps {
            assert_eq!(from.len(), to.len(), "the length was already announced");
        }
        *self.swaps.lock().unwrap() = swaps;
        self.swapped.store(0, SeqCst);
    }

    pub fn was_changed(&self) -> bool {
        self.swapped.load(SeqCst) > 0
    }
}
