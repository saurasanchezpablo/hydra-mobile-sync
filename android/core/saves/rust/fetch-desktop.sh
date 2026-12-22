#!/bin/sh
# Puts the desktop launcher's source, which the save code comes from, in desktop/: one fixed commit
# plus desktop.patch. Does nothing when it's already there.
set -eu
cd "$(dirname "$0")"

repository=https://github.com/GameOneDev/hydra
commit=864a0d0252189a7d20ad70ec1a4c21ba01c5471d

wanted="$commit $(git hash-object desktop.patch)"
[ "$(cat desktop/.fetched 2>/dev/null)" = "$wanted" ] && exit 0

rm -rf desktop
git init --quiet desktop
cd desktop
git sparse-checkout set --no-cone /Cargo.toml /VERSION /LICENSE '/crates/**/*.rs' '/crates/**/Cargo.toml' /crates/hydra-core/ \
    /crates/hydra-cloud-save/ /third_party/rusty-leveldb/ /tools/build-support/
git fetch --quiet --depth 1 --filter=blob:none "$repository" "$commit"
git -c advice.detachedHead=false checkout --quiet FETCH_HEAD
git apply ../desktop.patch
# cargo builds hydra-core again every time while this optional file is missing
: > .env
echo "$wanted" > .fetched
