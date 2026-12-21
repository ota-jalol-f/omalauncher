#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="${OUT:-$ROOT/app/src/main/jniLibs/arm64-v8a}"
REPO=https://github.com/avalv/burrow
BURROW=bac503fe4906c09c151d8e534771c7b7a9a18521
NDK_VERSION="$(sed -n 's/^NDK_VERSION=//p' "$ROOT/scripts/fetch-proot.sh")"
SDK="${ANDROID_HOME:-$(sed -n 's/^sdk\.dir=//p' "$ROOT/local.properties" 2>/dev/null)}"
NDK="$SDK/ndk/$NDK_VERSION"
[ -d "$NDK" ] || { echo "no NDK at $NDK; install ndk;$NDK_VERSION with sdkmanager" >&2; exit 1; }
TC="$(echo "$NDK"/toolchains/llvm/prebuilt/*/bin)"

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
git init -q "$WORK/burrow"
git -C "$WORK/burrow" fetch -q --depth 1 "$REPO" "$BURROW"
git -C "$WORK/burrow" checkout -q FETCH_HEAD
for p in "$ROOT"/patches/burrow/*.patch; do
  echo "applying $(basename "$p")"
  patch -d "$WORK/burrow" -p1 --quiet < "$p"
done
PATH="$TC:$PATH" make -s -C "$WORK/burrow" CC="$TC/clang" OUT="$WORK/libburrow.so"
"$TC/llvm-strip" "$WORK/libburrow.so"
"$TC/clang" --target=aarch64-linux-gnu -O2 -static -nostdlib -ffreestanding -fno-stack-protector -fuse-ld=lld \
  -o "$WORK/libexecfn.so" "$ROOT/patches/burrow/check/execfn.c"
"$TC/llvm-strip" "$WORK/libexecfn.so"
mkdir -p "$OUT"
cp "$WORK/libburrow.so" "$OUT/libburrow.so"
cp "$WORK/libexecfn.so" "$OUT/libexecfn.so"
(cd "$ROOT" && cat scripts/fetch-burrow.sh $(find patches/burrow -type f \( -name '*.patch' -o -name '*.c' \) | LC_ALL=C sort)) | { sha256sum 2>/dev/null || shasum -a 256; } | cut -d' ' -f1 > "$OUT/.burrow-source"
echo "done: $OUT/libburrow.so"
