#!/usr/bin/env bash
# Fetches the pinned hev-socks5-tunnel submodule (tag 2.9.3) with its own
# submodules. Run once after cloning / unzipping this project.
set -euo pipefail
cd "$(dirname "$0")/.."

HEV_PATH="app/src/main/jni/hev-socks5-tunnel"
HEV_TAG="2.9.3"
HEV_URL="https://github.com/heiher/hev-socks5-tunnel.git"

if [ -f "$HEV_PATH/Android.mk" ]; then
    # Present already; still make sure its own submodules (lwIP etc.) are
    # fetched, otherwise the native build fails in CI checkouts that
    # cloned without --recursive.
    if [ -e "$HEV_PATH/.git" ]; then
        git -C "$HEV_PATH" submodule update --init --recursive
    fi
    echo "hev-socks5-tunnel already present at $HEV_PATH"
    exit 0
fi

if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
    # Proper git checkout: use the submodule machinery if a gitlink exists.
    git submodule update --init --recursive -- "$HEV_PATH" || true
fi

if [ ! -f "$HEV_PATH/Android.mk" ]; then
    # Zip download or no gitlink yet: clone the pinned tag directly.
    rm -rf "$HEV_PATH"
    git clone --recursive --branch "$HEV_TAG" --depth 1 "$HEV_URL" "$HEV_PATH"
fi

# Fail loudly rather than letting the native build fail mysteriously.
test -f "$HEV_PATH/Android.mk"
echo "hev-socks5-tunnel $HEV_TAG ready at $HEV_PATH. Now build with: ./gradlew assembleDebug"
