#!/usr/bin/env bash
set -euo pipefail
if [[ $# != 1 ]]; then
    echo "Usage: $0 HYPERDHT_SOURCE" >&2
    exit 2
fi
repo_root=$(cd "$(dirname "$0")/.." && pwd)
hyperdht=$(realpath "$1")
test -f "$hyperdht/deps/libudx/src/udx.c"
test -f "$hyperdht/deps/libudx/NOTICE"
# Both patches can already be applied on a second F-Droid preparation pass.
for name in kotlin-stream-open android-jni; do
    patch_file="$repo_root/fdroid/patches/$name.patch"
    if patch --dry-run --batch --forward --fuzz=0 -d "$hyperdht" -p1 < "$patch_file" >/dev/null; then
        patch --batch --forward --fuzz=0 -d "$hyperdht" -p1 < "$patch_file"
    else
        patch --dry-run --batch --reverse --fuzz=0 -d "$hyperdht" -p1 < "$patch_file" >/dev/null
        echo "$name already applied"
    fi
done
for file in Native HyperDHT KeyPair Server Stream Types; do
    cmp "$repo_root/app/src/main/java/com/hyperdht/$file.kt" \
        "$hyperdht/wrappers/kotlin/src/main/kotlin/com/hyperdht/$file.kt"
done
