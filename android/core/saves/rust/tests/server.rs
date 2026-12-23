//! The phone against a real hydra-server and the desktop launcher's own code. `test.sh` starts the
//! server; the tests share it and the process-wide server address, so they run one at a time.

mod support;

use std::collections::BTreeMap;
use std::fs::{self, Permissions};
use std::os::unix::fs::{PermissionsExt, symlink};
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::time::{Duration, Instant, SystemTime};

use hydra_saves::{NO_PREFIX, OFFLINE, OUTSIDE, Request, Step, UNSUPPORTED};
use support::*;

const RULES: [&str; 3] = [
    "<winAppData>/My Game",
    "<winDocuments>/My Games/*.sav",
    "<base>/Saves",
];

fn save_files(machine: &Machine) -> [PathBuf; 3] {
    let home = machine.home();
    [
        home.join("AppData/Roaming/My Game/profile.dat"),
        home.join("Documents/My Games/slot 1.sav"),
        machine.folder.join("Saves/deep/world.dat"),
    ]
}

fn save_everywhere(machine: &Machine, progress: &str) {
    for file in save_files(machine) {
        write(&file, progress);
    }
}

fn everywhere(progress: &str) -> BTreeMap<String, String> {
    [
        "game/Saves/deep/world.dat",
        "users/steamuser/AppData/Roaming/My Game/profile.dat",
        "users/steamuser/Documents/My Games/slot 1.sav",
    ]
    .map(|file| (file.to_string(), progress.to_string()))
    .into()
}

#[test]
#[ignore = "needs a server: test.sh"]
fn progress_goes_from_the_pc_to_the_phone_and_back_each_time() {
    Connection::start();
    let (account, game) = (Account::new("round-trip"), Game::new(&RULES));
    let (pc, phone) = (Pc::new(&account, &game), Phone::new(&account, &game));

    for round in 1..=3 {
        pc.play(|machine| save_everywhere(machine, &format!("PC {round}")));
        let from_pc = pc.snapshot();
        assert_eq!(phone.sync(Step::BeforeGame), done("restore", "synced"));
        assert_eq!(phone.machine.files(), everywhere(&format!("PC {round}")));

        // the phone finds the same files, under the same names and with the same hashes
        assert_eq!(phone.sync(Step::Sync), done("none", "synced"));
        assert_eq!(pc.snapshot(), from_pc);

        save_everywhere(&phone.machine, &format!("phone {round}"));
        assert_eq!(phone.sync(Step::Sync), done("upload", "synced"));
        let from_phone = pc.snapshot();
        let names = |snapshot: &hydra_cloud_save::model::RestoreManifest| -> Vec<_> {
            let mut names: Vec<_> = snapshot
                .files
                .iter()
                .map(|f| {
                    (
                        f.raw_path.clone(),
                        f.relative_path.clone(),
                        f.variant_id.clone(),
                    )
                })
                .collect();
            names.sort();
            names
        };
        assert_eq!(names(&from_phone), names(&from_pc));

        pc.start();
        assert_eq!(pc.machine.files(), everywhere(&format!("phone {round}")));
    }
}

#[test]
#[ignore = "needs a server: test.sh"]
fn a_save_deleted_in_the_game_is_deleted_on_the_pc_but_a_lost_one_comes_back() {
    Connection::start();
    let (account, game) = (Account::new("delete"), Game::new(&RULES));
    let (pc, phone) = (Pc::new(&account, &game), Phone::new(&account, &game));
    pc.play(|machine| save_everywhere(machine, "PC"));
    phone.sync(Step::BeforeGame);
    let slot = phone.machine.home().join("Documents/My Games/slot 1.sav");

    // before the game nothing can have been deleted on purpose
    fs::remove_file(&slot).unwrap();
    assert_eq!(phone.sync(Step::BeforeGame), done("restore", "synced"));
    assert_eq!(phone.machine.files(), everywhere("PC"));

    fs::remove_file(&slot).unwrap();
    phone.sync(Step::Sync);
    pc.start();
    assert_eq!(pc.machine.files(), phone.machine.files());
    assert_eq!(pc.machine.files().len(), 2);
}

#[test]
#[ignore = "needs a server: test.sh"]
fn in_a_conflict_nothing_changes_until_one_side_is_chosen() {
    Connection::start();
    for (choice, kept) in [(Step::KeepPhone, "phone"), (Step::KeepServer, "PC again")] {
        let (account, game) = (Account::new("conflict"), Game::new(&RULES));
        let (pc, phone) = (Pc::new(&account, &game), Phone::new(&account, &game));
        pc.play(|machine| save_everywhere(machine, "PC"));
        phone.sync(Step::BeforeGame);

        save_everywhere(&phone.machine, "phone");
        pc.play(|machine| save_everywhere(machine, "PC again"));
        let on_server = pc.snapshot();
        for step in [Step::BeforeGame, Step::Sync] {
            let reply = phone.sync(step);
            assert!(reply.phone_changed_at < reply.server_changed_at);
            assert_conflict(reply);
            assert_eq!(phone.machine.files(), everywhere("phone"));
            assert_eq!(pc.snapshot(), on_server);
        }

        assert_eq!(phone.sync(choice).state, Some("synced"));
        assert_eq!(phone.machine.files(), everywhere(kept));
        pc.start();
        assert_eq!(pc.machine.files(), everywhere(kept));
    }
}

#[test]
#[ignore = "needs a server: test.sh"]
fn in_a_conflict_the_dates_are_those_of_the_saves_not_of_the_upload() {
    Connection::start();
    let (account, game) = (Account::new("dates"), Game::new(&RULES));
    let (pc, phone) = (Pc::new(&account, &game), Phone::new(&account, &game));
    save_everywhere(&phone.machine, "phone");
    // played the day before, uploaded only now
    pc.play(|machine| {
        save_everywhere(machine, "PC");
        let yesterday = SystemTime::now() - Duration::from_secs(24 * 60 * 60);
        for file in save_files(machine) {
            let file = fs::File::options().write(true).open(file).unwrap();
            file.set_modified(yesterday).unwrap();
        }
    });
    let reply = phone.sync(Step::BeforeGame);
    assert!(
        reply.server_changed_at < reply.phone_changed_at,
        "{reply:?}"
    );
    assert_conflict(reply);
}

#[test]
#[ignore = "needs a server: test.sh"]
fn two_different_saves_that_never_met_are_a_conflict() {
    Connection::start();
    let (account, game) = (Account::new("first"), Game::new(&RULES));
    let (pc, phone) = (Pc::new(&account, &game), Phone::new(&account, &game));
    pc.play(|machine| save_everywhere(machine, "PC"));
    save_everywhere(&phone.machine, "phone");
    assert_conflict(phone.sync(Step::BeforeGame));
    assert_eq!(phone.machine.files(), everywhere("phone"));
}

#[test]
#[ignore = "needs a server: test.sh"]
fn a_lost_connection_leaves_the_saves_alone_and_the_next_sync_finishes() {
    let connection = Connection::start();
    let (account, game) = (Account::new("connection"), Game::new(&RULES));
    let (pc, phone) = (Pc::new(&account, &game), Phone::new(&account, &game));
    pc.play(|machine| save_everywhere(machine, "PC"));

    connection.lose();
    save_everywhere(&phone.machine, "phone");
    assert_eq!(phone.sync(Step::BeforeGame), failed(OFFLINE));
    assert_eq!(phone.machine.files(), everywhere("phone"));
    connection.restore();
    assert_eq!(phone.sync(Step::KeepServer).state, Some("synced"));

    // cut at different moments, on the way in and on the way out
    let big = |name: &str| name.repeat(100_000);
    let mut cuts = 0;
    for bytes in [1_000, 3_000, 6_000, 12_000, 60_000, 250_000] {
        pc.start();
        let before = phone.machine.files();
        let progress = big(&format!("PC {bytes} "));
        pc.play(|machine| save_everywhere(machine, &progress));
        connection.lose_after(bytes);
        let reply = phone.sync(Step::BeforeGame);
        if connection.is_lost() && reply.error.is_some() {
            cuts += 1;
            assert_eq!(reply, failed(OFFLINE), "after {bytes} bytes");
            assert_eq!(phone.machine.files(), before, "after {bytes} bytes");
        }
        connection.restore();
        assert_eq!(phone.sync(Step::BeforeGame).state, Some("synced"));
        assert_eq!(phone.machine.files(), everywhere(&progress));

        let progress = big(&format!("phone {bytes} "));
        save_everywhere(&phone.machine, &progress);
        connection.lose_after(bytes);
        let reply = phone.sync(Step::Sync);
        cuts += i32::from(reply == failed(OFFLINE));
        assert_eq!(phone.machine.files(), everywhere(&progress));
        connection.restore();
        assert_eq!(phone.sync(Step::Sync).state, Some("synced"));
        pc.start();
        assert_eq!(pc.machine.files(), everywhere(&progress));
    }
    assert!(cuts >= 8, "only {cuts} of 12 syncs were cut");
}

#[test]
#[ignore = "needs a server: test.sh"]
fn a_server_without_the_save_never_takes_the_phones() {
    Connection::start();
    for (step, reply) in [
        (Step::BeforeGame, done("none", "local-ahead")),
        (Step::Sync, done("upload", "synced")),
    ] {
        for moved in [true, false] {
            let (account, game) = (Account::new("empty"), Game::new(&RULES));
            let (pc, mut phone) = (Pc::new(&account, &game), Phone::new(&account, &game));
            pc.play(|machine| save_everywhere(machine, "PC"));
            phone.sync(Step::BeforeGame);
            save_everywhere(&phone.machine, "phone");
            assert_eq!(phone.sync(Step::Sync), done("upload", "synced"));

            if moved {
                phone.request.server = std::env::var("HYDRA_E2E_NEW_SERVER").unwrap();
            } else {
                pc.empty_server();
            }
            assert_eq!(phone.sync(step), reply, "moved: {moved}");
            assert_eq!(phone.machine.files(), everywhere("phone"), "moved: {moved}");
        }
    }
}

#[test]
#[ignore = "needs a server: test.sh"]
fn a_save_the_server_got_after_losing_the_last_one_is_a_conflict() {
    Connection::start();
    let (account, game) = (Account::new("refilled"), Game::new(&RULES));
    let (pc, phone) = (Pc::new(&account, &game), Phone::new(&account, &game));
    pc.play(|machine| save_everywhere(machine, "PC"));
    phone.sync(Step::BeforeGame);
    pc.empty_server();
    pc.play(|machine| save_everywhere(machine, "an older one"));
    assert_conflict(phone.sync(Step::BeforeGame));
    assert_eq!(phone.machine.files(), everywhere("PC"));
}

#[test]
#[ignore = "needs a server: test.sh"]
fn a_save_missing_since_before_the_game_isnt_deleted_elsewhere() {
    let connection = Connection::start();
    let slot = |machine: &Machine, slot: u32| machine.folder.join(format!("Saves/{slot}.dat"));
    for choice in [None, Some(Step::KeepPhone), Some(Step::KeepServer)] {
        let (account, game) = (Account::new("missing"), Game::new(&RULES));
        let (pc, phone) = (Pc::new(&account, &game), Phone::new(&account, &game));
        pc.play(|machine| (1..=3).for_each(|at| write(&slot(machine, at), "PC")));
        phone.sync(Step::BeforeGame);

        // the game was deleted and downloaded again, and starts without a connection
        fs::remove_dir_all(phone.machine.folder.join("Saves")).unwrap();
        connection.lose();
        assert_eq!(phone.sync(Step::BeforeGame), failed(OFFLINE));
        write(&slot(&phone.machine, 1), "phone");
        connection.restore();
        if let Some(choice) = choice {
            pc.play(|machine| write(&slot(machine, 1), "PC again"));
            assert_conflict(phone.sync(Step::Sync));
            assert_eq!(phone.sync(choice).state, Some("synced"));
        } else {
            assert_eq!(phone.sync(Step::Sync).state, Some("synced"));
        }

        let first = match choice {
            Some(Step::KeepServer) => "PC again",
            _ => "phone",
        };
        let expected = [(1, first), (2, "PC"), (3, "PC")]
            .map(|(at, content)| (format!("game/Saves/{at}.dat"), content.to_string()));
        assert_eq!(phone.machine.files(), expected.clone().into(), "{choice:?}");
        pc.start();
        assert_eq!(pc.machine.files(), expected.into(), "{choice:?}");
    }
}

#[test]
#[ignore = "needs a server: test.sh"]
fn a_save_gone_before_a_late_sync_comes_back() {
    let connection = Connection::start();
    let (account, game) = (Account::new("late"), Game::new(&RULES));
    let (pc, phone) = (Pc::new(&account, &game), Phone::new(&account, &game));
    pc.play(|machine| save_everywhere(machine, "PC"));
    phone.sync(Step::BeforeGame);
    connection.lose();
    assert_eq!(phone.sync(Step::Sync), failed(OFFLINE));
    // the game is deleted and downloaded again before the connection is back
    let saves = phone.machine.folder.join("Saves");
    fs::remove_dir_all(&saves).unwrap();
    fs::create_dir(&saves).unwrap();
    connection.restore();
    assert_eq!(phone.sync(Step::Sync).state, Some("synced"));
    assert_eq!(phone.machine.files(), everywhere("PC"));
    pc.start();
    assert_eq!(pc.machine.files(), everywhere("PC"));
}

#[test]
#[ignore = "needs a server: test.sh"]
fn a_late_sync_doesnt_bring_back_a_deleted_game() {
    let connection = Connection::start();
    let (account, game) = (Account::new("uninstalled"), Game::new(&RULES));
    let (pc, phone) = (Pc::new(&account, &game), Phone::new(&account, &game));
    pc.play(|machine| save_everywhere(machine, "PC"));
    phone.sync(Step::BeforeGame);
    save_everywhere(&phone.machine, "phone");
    connection.lose();
    assert_eq!(phone.sync(Step::Sync), failed(OFFLINE));
    fs::remove_dir_all(&phone.machine.folder).unwrap();
    connection.restore();
    let (on_phone, on_server) = (phone.machine.files(), pc.snapshot());
    assert_eq!(phone.sync(Step::Sync), failed(OUTSIDE));
    assert!(!phone.machine.folder.exists());
    assert_eq!(phone.machine.files(), on_phone);
    assert_eq!(pc.snapshot(), on_server);

    // downloaded again
    fs::create_dir_all(&phone.machine.folder).unwrap();
    write(&phone.machine.exe, "MZ");
    assert_eq!(phone.sync(Step::Sync).state, Some("synced"));
    let mut expected = everywhere("phone");
    expected.insert("game/Saves/deep/world.dat".into(), "PC".into());
    assert_eq!(phone.machine.files(), expected);
}

const SLOTS: usize = 150;

/// The `old` save doesn't have every slot yet.
fn slots(progress: &str) -> BTreeMap<String, String> {
    (0..SLOTS)
        .filter(|slot| progress != "old" || slot % 3 != 0)
        .map(|slot| {
            (
                format!("users/steamuser/AppData/Roaming/My Game/{slot}.sav"),
                format!("{progress} {slot}"),
            )
        })
        .collect()
}

fn save_slots(machine: &Machine, progress: &str) {
    for (file, content) in slots(progress) {
        write(
            &machine.users.join(file.strip_prefix("users/").unwrap()),
            content,
        );
    }
}

/// Only does something when `sync_elsewhere` starts it.
#[test]
#[ignore = "needs a server: test.sh"]
fn a_phone_in_another_process() {
    let Ok(request) = std::env::var("HYDRA_PHONE_REQUEST") else {
        return;
    };
    let root = std::env::var("HYDRA_PHONE_ROOT").unwrap();
    let root = Path::new(&root);
    let saves =
        hydra_saves::Saves::open(&root.join("phone-data"), &root.join("phone-cache")).unwrap();
    saves.sync(&serde_json::from_str(&request).unwrap());
}

/// What the engine calls the new file next to `file` (`stage`) and the old one it replaces (`backup`).
fn artifact(file: &Path, kind: &str) -> PathBuf {
    let folder = file.parent().unwrap().canonicalize().unwrap();
    let real = folder.join(file.file_name().unwrap());
    let id = <sha2::Sha256 as sha2::Digest>::digest(real.to_str().unwrap());
    file.with_file_name(format!(".hydra-restore-{id:x}-{kind}"))
}

/// A phone with `old` saves on it, killed while it was putting the PC's `new` ones in place.
fn killed_halfway(account: &Account, game: &Game) -> Machine {
    let pc = Pc::new(account, game);
    // Not even its first sync runs here: only one process may have its database open.
    let machine = Machine::phone(account.root.join("phone"));
    game.keep_rules(&account.root.join("phone-data"));
    let sync_elsewhere = || {
        let request = serde_json::json!({
            "step": "beforeGame", "server": server_url(), "accessToken": account.token,
            "shop": "steam", "objectId": game.id, "title": "My Game",
            "executable": machine.exe, "folder": machine.folder, "prefix": machine.prefix,
        });
        Command::new(std::env::current_exe().unwrap())
            .args(["--ignored", "--exact", "a_phone_in_another_process"])
            .env("HYDRA_PHONE_REQUEST", request.to_string())
            .env("HYDRA_PHONE_ROOT", &account.root)
            .stdout(Stdio::null())
            .spawn()
            .unwrap()
    };
    pc.play(|machine| save_slots(machine, "old"));
    assert!(sync_elsewhere().wait().unwrap().success());
    assert_eq!(machine.files(), slots("old"));

    pc.play(|machine| save_slots(machine, "new"));
    let mut phone = sync_elsewhere();
    let started = Instant::now();
    while artifacts(&machine, "backup").len() < SLOTS / 3 {
        assert!(
            phone.try_wait().unwrap().is_none(),
            "it finished before it was killed"
        );
        assert!(
            started.elapsed() < Duration::from_secs(60),
            "it never got to the files"
        );
    }
    phone.kill().unwrap();
    phone.wait().unwrap();
    machine
}

fn slot_folder(machine: &Machine) -> PathBuf {
    machine.home().join("AppData/Roaming/My Game")
}

fn artifacts(machine: &Machine, kind: &str) -> Vec<PathBuf> {
    fs::read_dir(slot_folder(machine))
        .unwrap()
        .flatten()
        .map(|file| file.path())
        .filter(|path| path.to_string_lossy().ends_with(&format!("-{kind}")))
        .collect()
}

#[test]
#[ignore = "needs a server: test.sh"]
fn a_restore_killed_halfway_is_undone_even_without_a_connection() {
    let connection = Connection::start();
    let (account, game) = (Account::new("killed"), Game::new(&RULES));
    let machine = killed_halfway(&account, &game);
    let folder = slot_folder(&machine);
    let slot = |at: usize| folder.join(format!("{at}.sav"));

    let had_none = (0..SLOTS).filter(|at| at % 3 == 0);
    assert!(had_none.map(slot).any(|slot| slot.exists()));
    // the names the undo looks for are the engine's own
    let (backups, stages) = (artifacts(&machine, "backup"), artifacts(&machine, "stage"));
    assert!(backups.len() >= SLOTS / 3 && !stages.is_empty());
    for (kind, found) in [("backup", backups), ("stage", stages)] {
        let expected: Vec<_> = (0..SLOTS).map(|at| artifact(&slot(at), kind)).collect();
        assert!(found.iter().all(|path| expected.contains(path)), "{kind}");
    }
    // the worst moment: an old file already aside, the new one not in its place yet
    let next = (0..SLOTS).map(slot).find(|slot| {
        artifact(slot, "stage").exists() && slot.exists() && !artifact(slot, "backup").exists()
    });
    let next = next.expect("not every file was replaced");
    fs::rename(&next, artifact(&next, "backup")).unwrap();
    assert_ne!(machine.files(), slots("old"));

    let phone = Phone::at(machine, &account.root, &account.token, &game);
    connection.lose();
    assert_eq!(phone.sync(Step::BeforeGame), failed(OFFLINE));
    assert_eq!(phone.machine.files(), slots("old"));

    connection.restore();
    assert_eq!(phone.sync(Step::BeforeGame), done("restore", "synced"));
    assert_eq!(phone.machine.files(), slots("new"));
}

#[test]
#[ignore = "needs a server: test.sh"]
fn a_restore_killed_halfway_keeps_the_old_save_of_a_file_it_cant_read() {
    let connection = Connection::start();
    let (account, game) = (Account::new("unreadable"), Game::new(&RULES));
    let machine = killed_halfway(&account, &game);
    let slot = (0..SLOTS)
        .map(|at| slot_folder(&machine).join(format!("{at}.sav")))
        .find(|slot| slot.exists() && artifact(slot, "backup").exists())
        .unwrap();
    let phone = Phone::at(machine, &account.root, &account.token, &game);
    connection.lose();

    fs::set_permissions(&slot, Permissions::from_mode(0o000)).unwrap();
    assert_eq!(phone.sync(Step::BeforeGame), failed("failed"));
    assert!(artifact(&slot, "backup").exists());
    // only this game waits for it
    let other_game = Request {
        object_id: "1".into(),
        ..phone.request.clone()
    };
    assert_eq!(phone.saves.sync(&other_game), failed(OFFLINE));

    fs::set_permissions(&slot, Permissions::from_mode(0o600)).unwrap();
    assert_eq!(phone.sync(Step::BeforeGame), failed(OFFLINE));
    assert_eq!(phone.machine.files(), slots("old"));
}

#[test]
#[ignore = "needs a server: test.sh"]
fn what_the_game_wrote_after_a_killed_restore_stays() {
    Connection::start();
    let (account, game) = (Account::new("played"), Game::new(&RULES));
    let machine = killed_halfway(&account, &game);
    // started without the undo, which the app never does
    let replaced = (0..SLOTS)
        .find(|at| {
            let slot = slot_folder(&machine).join(format!("{at}.sav"));
            slot.exists() && artifact(&slot, "backup").exists()
        })
        .unwrap();
    let name = format!("AppData/Roaming/My Game/{replaced}.sav");
    write(&machine.home().join(&name), "played since");
    let mut expected = slots("old");
    expected.insert(format!("users/steamuser/{name}"), "played since".into());

    let phone = Phone::at(machine, &account.root, &account.token, &game);
    let signed_out = Request {
        step: Step::BeforeGame,
        access_token: String::new(),
        ..phone.request.clone()
    };
    assert_eq!(phone.saves.sync(&signed_out), failed(UNSUPPORTED));
    assert_eq!(phone.machine.files(), expected);
    assert_conflict(phone.sync(Step::BeforeGame));
    assert_eq!(phone.machine.files(), expected);
}

#[test]
#[ignore = "needs a server: test.sh"]
fn a_restore_killed_after_its_last_file_stays() {
    Connection::start();
    let (account, game) = (Account::new("cleanup"), Game::new(&RULES));
    let machine = killed_halfway(&account, &game);
    // as if it had gone on, and was killed while removing the old files
    for at in 0..SLOTS {
        let slot = slot_folder(&machine).join(format!("{at}.sav"));
        let (stage, backup) = (artifact(&slot, "stage"), artifact(&slot, "backup"));
        if stage.exists() {
            if slot.exists() {
                fs::rename(&slot, &backup).unwrap();
            }
            fs::rename(&stage, &slot).unwrap();
        }
        if at % 2 == 0 && backup.exists() {
            fs::remove_file(&backup).unwrap();
        }
    }

    let phone = Phone::at(machine, &account.root, &account.token, &game);
    let no_server = Request {
        step: Step::BeforeGame,
        server: String::new(),
        ..phone.request.clone()
    };
    assert_eq!(phone.saves.sync(&no_server), failed(UNSUPPORTED));
    assert_eq!(phone.machine.files(), slots("new"));
    assert_eq!(phone.sync(Step::BeforeGame).state, Some("synced"));
    assert_eq!(phone.machine.files(), slots("new"));
}

#[test]
#[ignore = "needs a server: test.sh"]
fn a_path_from_the_server_cant_leave_the_game() {
    let connection = Connection::start();
    for (sent, received) in [
        ("deep/world.dat", "../../evil.dat"),
        ("deep/world.dat", "../../../e.dat"),
        ("deep/world.dat", "/tmp/evil1.dat"),
        ("deep/world.dat", "C:/a/evil1.dat"),
        ("deep/world.dat", "..\\evil33.dat"),
        ("<base>/Saves", "<base>/../.."),
        ("<base>/Saves", "/tmp/evilsav"),
        ("<base>/Saves", "<home>/evils"),
    ] {
        let (account, game) = (Account::new("outside"), Game::new(&RULES));
        let (pc, phone) = (Pc::new(&account, &game), Phone::new(&account, &game));
        pc.play(|machine| save_everywhere(machine, "PC"));
        let before = every_file(&account.root.join("phone"));

        // A server that means harm sends a hash that matches.
        let (hash, changed) = pc.hashes(sent, received);
        assert_ne!(hash, changed);
        connection.say_instead(&[(sent, received), (&hash, &changed)]);
        for step in [Step::BeforeGame, Step::Sync, Step::KeepServer] {
            let reply = phone.sync(step);
            assert!(
                connection.was_changed(),
                "{received} never reached the phone"
            );
            assert_ne!(reply.state, Some("synced"), "{received}");
        }
        connection.restore();
        let mut after = every_file(&account.root.join("phone"));
        // the engine marks the prefix as its own
        after.retain(|file| !file.ends_with(".hydra-cloud-save-environment-id"));
        // what else was in the snapshot may arrive, in its own place
        after.retain(|file| !file.ends_with("profile.dat") && !file.ends_with("slot 1.sav"));
        assert_eq!(after, before, "{received}");
        assert!(!Path::new("/tmp/evil1.dat").exists() && !Path::new("/tmp/evilsav").exists());
    }
}

#[test]
#[ignore = "needs a server: test.sh"]
fn a_save_folder_added_on_the_pc_stays_the_pcs_own() {
    Connection::start();
    let (account, game) = (Account::new("added"), Game::new(&RULES));
    let (pc, phone) = (Pc::new(&account, &game), Phone::new(&account, &game));
    let added = pc.machine.home().join("Documents/Extra Saves");
    write(&added.join("extra.sav"), "PC extra");
    pc.start();
    pc.add_save_folder(&added);
    pc.play(|machine| save_everywhere(machine, "PC"));
    let extra = || {
        let files = pc.snapshot().files;
        files
            .into_iter()
            .find(|file| file.relative_path == "extra.sav")
    };
    let uploaded = extra().expect("the folder is in the snapshot");

    // Someone has to say where it is on each machine, and the phone can't ask.
    assert_eq!(phone.sync(Step::BeforeGame), done("restore", "partial"));
    assert_eq!(phone.machine.files(), everywhere("PC"));
    assert!(!phone.machine.home().join("Documents/Extra Saves").exists());

    save_everywhere(&phone.machine, "phone");
    assert_eq!(phone.sync(Step::Sync), done("upload", "partial"));
    assert_eq!(extra(), Some(uploaded));
    pc.start();
    let mut on_pc = pc.machine.files();
    let kept = on_pc.remove("users/steamuser/Documents/Extra Saves/extra.sav");
    assert_eq!(kept.as_deref(), Some("PC extra"));
    assert_eq!(on_pc, everywhere("phone"));
}

/// Every path under `folder`, links not followed.
fn every_file(folder: &Path) -> Vec<String> {
    let mut found = Vec::new();
    let mut folders = vec![folder.to_path_buf()];
    while let Some(next) = folders.pop() {
        for entry in fs::read_dir(next).unwrap().flatten() {
            if entry.file_type().unwrap().is_dir() {
                folders.push(entry.path());
            } else {
                found.push(entry.path().to_string_lossy().into_owned());
            }
        }
    }
    found.sort();
    found
}

#[test]
#[ignore = "needs a server: test.sh"]
fn a_link_that_leaves_the_game_stops_the_sync() {
    Connection::start();
    let (account, game) = (Account::new("link"), Game::new(&RULES));
    let (pc, phone) = (Pc::new(&account, &game), Phone::new(&account, &game));
    pc.play(|machine| save_everywhere(machine, "PC"));

    // a whole folder, on the way in
    let elsewhere = account.root.join("elsewhere");
    fs::create_dir_all(&elsewhere).unwrap();
    let documents = phone.machine.home().join("Documents");
    fs::remove_dir(&documents).unwrap();
    symlink(&elsewhere, &documents).unwrap();
    for step in [Step::BeforeGame, Step::Sync] {
        assert_eq!(phone.sync(step), failed(OUTSIDE));
    }
    assert_eq!(fs::read_dir(&elsewhere).unwrap().count(), 0);
    fs::remove_file(&documents).unwrap();
    fs::create_dir(&documents).unwrap();
    assert_eq!(phone.sync(Step::BeforeGame), done("restore", "synced"));

    // one of the app's own files, on the way out
    let on_server = pc.snapshot();
    write(&elsewhere.join("session"), "secret");
    symlink(
        elsewhere.join("session"),
        phone.machine.folder.join("Saves/stolen.dat"),
    )
    .unwrap();
    phone.sync(Step::Sync);
    assert_eq!(pc.snapshot(), on_server);
}

#[test]
#[ignore = "needs a server: test.sh"]
fn a_game_that_was_never_started_has_nowhere_to_put_saves() {
    Connection::start();
    let (account, game) = (Account::new("unstarted"), Game::new(&RULES));
    let (pc, phone) = (Pc::new(&account, &game), Phone::new(&account, &game));
    pc.play(|machine| save_everywhere(machine, "PC"));
    fs::remove_dir_all(&phone.machine.prefix).unwrap();
    assert_eq!(phone.sync(Step::BeforeGame), failed(NO_PREFIX));
    assert!(!phone.machine.prefix.exists());
}

#[test]
#[ignore = "needs a server: test.sh"]
fn the_access_token_never_reaches_the_disk() {
    Connection::start();
    let (account, game) = (Account::new("token"), Game::new(&RULES));
    let phone = Phone::new(&account, &game);
    save_everywhere(&phone.machine, "phone");
    assert_eq!(phone.sync(Step::Sync), done("upload", "synced"));
    let token = account.token.as_bytes();
    let files = every_file(&account.root);
    assert!(files.iter().any(|file| file.contains("phone-data/db")));
    for file in files {
        // links to folders are listed too
        let content = fs::read(&file).unwrap_or_default();
        assert!(
            !content.windows(token.len()).any(|part| part == token),
            "{file}"
        );
    }
}
