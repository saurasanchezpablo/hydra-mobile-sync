#!/bin/sh
# Runs every test of the save code, the ones that need a server against a real hydra-server.
# Needs Rust, git, curl and Node.
set -eu
cd "$(dirname "$0")"

repository=https://github.com/GameOneDev/hydra-server
commit=8d78a7e5663d15f8d9e8b68a563c5a8397b086ea

./fetch-desktop.sh
target="${CARGO_TARGET_DIR:-$PWD/target}"
server="$target/hydra-server-$commit"
if [ ! -d "$server" ]; then
    rm -rf "$server.part"
    git init --quiet "$server.part"
    git -C "$server.part" fetch --quiet --depth 1 "$repository" "$commit"
    git -C "$server.part" -c advice.detachedHead=false checkout --quiet FETCH_HEAD
    mv "$server.part" "$server"
fi
CARGO_TARGET_DIR="$target/server" cargo build --locked --manifest-path "$server/Cargo.toml"

export MAIN_VITE_API_URL=http://127.0.0.1:9911
cargo test --locked --no-run

data="$(mktemp -d)"
node "$server/tests/e2e/stub-official-api.mjs" > "$data/official.log" 2>&1 &
official=$!
# Its address is the tests' own connection, so they can cut its downloads too.
HYDRA_SERVER_BIND=127.0.0.1:8799 HYDRA_SERVER_PUBLIC_URL=http://127.0.0.1:8798 HYDRA_SERVER_DATA_DIR="$data/server" \
    HYDRA_OFFICIAL_API_URL="$MAIN_VITE_API_URL" HYDRA_SERVER_SECRET=only-for-tests HYDRA_AUTO_DELETE_SAVES=false \
    "$target/server/debug/hydra-server" > "$data/server.log" 2>&1 &
running=$!
trap 'kill $official $running 2>/dev/null; rm -rf "$data"' EXIT
tries=0
until curl --silent --fail --output /dev/null http://127.0.0.1:8799/health; do
    tries=$((tries + 1))
    if [ $tries -gt 100 ] || ! kill -0 $running; then
        cat "$data/server.log"
        exit 1
    fi
    sleep 0.1
done

cargo test --locked --test locations
HYDRA_E2E_SERVER=http://127.0.0.1:8798 HYDRA_E2E_UPSTREAM=127.0.0.1:8799 \
    cargo test --locked --test server -- --ignored --test-threads=1 "$@"
