# Amphora

The player that runs Windows games inside Hydra: Proton (Wine), FEX, DXVK, vkd3d-proton and Turnip, with the game in a process of its own.

The `sdk` and `ui` modules are a copy of [amphora-dev/amphora](https://github.com/amphora-dev/amphora) at `df61e99140e41682e1343a86806716572c8ac4ee`, under the Apache License 2.0 in [LICENSE](LICENSE). The JetBrains Mono fonts in `ui` are under the SIL Open Font License, in [ui/OFL-JetBrainsMono.txt](ui/OFL-JetBrainsMono.txt).

## Changed here

- `sdk/build.gradle.kts` and `ui/build.gradle.kts` are rewritten for this project's version catalog.
- `sdk/src/main/assets/amphora/recipe.json` has no `shaderCacheUrl`. With one, Amphora uploads the shaders each game compiles to its author's server, and downloads other people's.
- `SessionController.isBusy()` is public. Hydra never syncs the saves of a game that is running.

Everything else is as published, tests included, so a newer version can be copied over and these changes made again.

## What it downloads

The Windows runtime isn't in this repository or in the app. The phone downloads it once from [amphora-engine](https://github.com/amphora-dev/amphora-engine)'s releases, from the address in `recipe.json`, and refuses it unless its SHA-256 matches. Its parts keep their own licenses, Wine's LGPL 2.1 among them.

## Limits

Android 12, 64-bit ARM and Adreno 7xx or 8xx graphics. The app itself still starts on Android 8: `feature/play` never touches this code below Android 12.

A game runs as the same Android user as Hydra. It can read and change the phone's storage (`D:`) and Hydra's private files (`Z:` is `/`), and use the network. Taking `Z:` away wouldn't stop that, because a Windows program under Wine can still call Linux directly. The play sheet says so before it asks for access to all files.
