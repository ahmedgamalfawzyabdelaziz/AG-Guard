#!/usr/bin/env bash
# Fetches the pinned hev-socks5-tunnel submodule (tag 2.9.3) with its own
# submodules. Run once after cloning / unzipping this project.
# The tag is pinned by commit SHA and verified after fetch: a moved
# tag or a tampered checkout fails loudly instead of building.
set -euo pipefail
cd "$(dirname "$0")/.."

HEV_PATH="app/src/main/jni/hev-socks5-tunnel"
HEV_TAG="2.9.3"
HEV_SHA="b9b9b7b9b0febe32bb5d8cdb9ffa414d94242b75"
HEV_URL="https://github.com/heiher/hev-socks5-tunnel.git"

verify_hev() {
    if [ ! -e "$HEV_PATH/.git" ]; then
        echo "hev-socks5-tunnel at $HEV_PATH is not a git checkout; cannot verify pinned commit" >&2
        exit 1
    fi
    local actual
    actual="$(git -C "$HEV_PATH" rev-parse HEAD)"
    if [ "$actual" != "$HEV_SHA" ]; then
        echo "hev-socks5-tunnel commit mismatch: expected $HEV_SHA (tag $HEV_TAG), got $actual" >&2
        exit 1
    fi
}

if [ -f "$HEV_PATH/Android.mk" ]; then
    # Present already; still make sure its own submodules (lwIP etc.) are
    # fetched, otherwise the native build fails in CI checkouts that
    # cloned without --recursive.
    if [ -e "$HEV_PATH/.git" ]; then
        # Move a stale checkout onto the pinned commit if needed.
        if [ "$(git -C "$HEV_PATH" rev-parse HEAD)" != "$HEV_SHA" ]; then
            git -C "$HEV_PATH" fetch --depth 1 origin tag "$HEV_TAG"
            git -C "$HEV_PATH" checkout --detach "$HEV_SHA"
        fi
        git -C "$HEV_PATH" submodule update --init --recursive
    fi
    verify_hev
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

# Fail loudly rather than letting the native build fail mysteriously,
# and never build an unverified native core.
test -f "$HEV_PATH/Android.mk"
verify_hev
echo "hev-socks5-tunnel $HEV_TAG ($HEV_SHA) ready at $HEV_PATH. Now build with: ./gradlew assembleDebug"
