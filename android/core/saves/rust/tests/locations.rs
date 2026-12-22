//! Save locations as the Ludusavi manifest writes them, found in the phone's prefix just as in a
//! usual one on a PC.

mod support;

use support::*;

/// The rule, a file it covers (`~` is the Windows user's folder, `.` the game's), what a snapshot
/// calls it inside the rule, and the store account it belongs to.
const LOCATIONS: [(&str, &str, &str, &str); 13] = [
    (
        "<winAppData>/StardewValley/Saves",
        "~/AppData/Roaming/StardewValley/Saves/Farm_1/Farm_1",
        "Farm_1/Farm_1",
        "",
    ),
    (
        "<winLocalAppData>/DeadCells",
        "~/AppData/Local/DeadCells/save/user_0.dat",
        "save/user_0.dat",
        "",
    ),
    (
        "<home>/AppData/LocalLow/Team Cherry/Hollow Knight/*.dat",
        "~/AppData/LocalLow/Team Cherry/Hollow Knight/user1.dat",
        "user1.dat",
        "",
    ),
    (
        "<winLocalAppData>Low/Studio/Game",
        "~/AppData/LocalLow/Studio/Game/a.sav",
        "a.sav",
        "",
    ),
    (
        "<winDocuments>/My Games/Skyrim/Saves",
        "~/Documents/My Games/Skyrim/Saves/Save 1.ess",
        "Save 1.ess",
        "",
    ),
    (
        "<home>/Saved Games/Hades",
        "~/Saved Games/Hades/Profile1.sav",
        "Profile1.sav",
        "",
    ),
    ("<base>/Saves", "./Saves/0.celeste", "0.celeste", ""),
    ("<base>/profile.ini", "./profile.ini", "profile.ini", ""),
    (
        "<base>/users/*/save.bin",
        "./users/player/save.bin",
        "player/save.bin",
        "",
    ),
    (
        "<winPublic>/Documents/Steam/CODEX/1",
        "~/../Public/Documents/Steam/CODEX/1/remote/s.sav",
        "remote/s.sav",
        "",
    ),
    (
        "<winProgramData>/Studio/Game",
        "~/../../ProgramData/Studio/Game/x.sav",
        "x.sav",
        "",
    ),
    (
        "<winAppData>/EldenRing/<storeUserId>",
        "~/AppData/Roaming/EldenRing/76561197960287930/ER0000.sl2",
        "ER0000.sl2",
        "76561197960287930",
    ),
    (
        "<winDocuments>/<storeUserId>/Tale",
        "~/Documents/player-one/Tale/1.sav",
        "1.sav",
        "player-one",
    ),
];

fn save_at(machine: &Machine, file: &str) {
    let path = match file.split_once('/').unwrap() {
        ("~", rest) => match rest.strip_prefix("../../") {
            Some(rest) => machine.prefix.join("drive_c").join(rest),
            None => machine.users.join("steamuser").join(rest),
        },
        (_, rest) => machine.folder.join(rest),
    };
    write(&path, format!("saved in {file}"));
}

#[test]
fn every_kind_of_location_is_found_as_on_a_pc() {
    let account = Account::new("locations");
    for (at, (rule, file, inside, store_account)) in LOCATIONS.into_iter().enumerate() {
        let game = Game::new(&[rule]);
        let pc = Machine::pc(account.root.join(format!("pc{at}")));
        let phone = Machine::phone(account.root.join(format!("phone{at}")));
        for machine in [&pc, &phone] {
            save_at(machine, file);
            // next to it, and not a save
            save_at(machine, "~/AppData/Roaming/Other/file.txt");
        }
        let found = scan(&phone, &game);
        let expected = (rule.to_string(), inside.to_string(), store_account.into());
        assert_eq!(found.0, [expected], "{rule}");
        assert_eq!(found, scan(&pc, &game), "{rule}");
    }
}

#[test]
fn all_of_them_together_make_the_same_snapshot() {
    let account = Account::new("together");
    let game = Game::new(&LOCATIONS.map(|(rule, ..)| rule));
    let pc = Machine::pc(account.root.join("pc"));
    let phone = Machine::phone(account.root.join("phone"));
    for (_, file, ..) in LOCATIONS {
        save_at(&pc, file);
        save_at(&phone, file);
    }
    let found = scan(&phone, &game);
    assert_eq!(found.0.len(), LOCATIONS.len());
    assert_eq!(found, scan(&pc, &game));
}

#[test]
fn rules_for_another_system_or_store_are_left_out() {
    let account = Account::new("other-system");
    let phone = Machine::phone(account.root.clone());
    let mut game = Game::new(&["<winAppData>/Game"]);
    for (path, when) in [
        ("<xdgData>/Game", serde_json::json!([{ "os": "linux" }])),
        (
            "<home>/Library/Application Support/Game",
            serde_json::json!([{ "os": "mac" }]),
        ),
        (
            "<winDocuments>/Epic",
            serde_json::json!([{ "os": "windows", "store": "epic" }]),
        ),
    ] {
        game.rules
            .push(serde_json::json!({ "path": path, "tags": ["save"], "when": when }));
    }
    save_at(&phone, "~/AppData/Roaming/Game/1.sav");
    save_at(&phone, "~/.local/share/Game/1.sav");
    save_at(&phone, "~/Library/Application Support/Game/1.sav");
    save_at(&phone, "~/Documents/Epic/1.sav");
    let found: Vec<_> = scan(&phone, &game).0.into_iter().map(|f| f.0).collect();
    assert_eq!(found, ["<winAppData>/Game"]);
}
