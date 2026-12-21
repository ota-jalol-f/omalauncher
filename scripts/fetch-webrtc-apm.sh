#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="${OUT:-$ROOT/app/src/main/cpp/third_party/webrtc-apm}"
APM=v2.1
MESON=1.6.1
NDK_VERSION="$(sed -n 's/^NDK_VERSION=//p' "$ROOT/scripts/fetch-proot.sh")"
CMAKE_VERSION="$(sed -n 's/^CMAKE_VERSION=//p' "$ROOT/scripts/fetch-sherpa.sh")"
SDK="${ANDROID_HOME:-$(sed -n 's/^sdk\.dir=//p' "$ROOT/local.properties" 2>/dev/null)}"
NDK="$SDK/ndk/$NDK_VERSION"
[ -d "$NDK" ] || { echo "no NDK at $NDK; install ndk;$NDK_VERSION with sdkmanager" >&2; exit 1; }
TC="$(echo "$NDK"/toolchains/llvm/prebuilt/*/bin)"
NINJA_DIR="$SDK/cmake/$CMAKE_VERSION/bin"
[ -x "$NINJA_DIR/ninja" ] || NINJA_DIR="$(dirname "$(command -v ninja)")"

WORK="${APM_WORK:-$ROOT/bench/webrtc-apm}"
mkdir -p "$WORK"
[ -f "$WORK/meson-$MESON/meson.py" ] || curl -sSL "https://github.com/mesonbuild/meson/releases/download/$MESON/meson-$MESON.tar.gz" | tar -C "$WORK" -xz
[ -d "$WORK/src-$APM" ] || git -c advice.detachedHead=false clone -q --depth 1 --branch "$APM" https://gitlab.freedesktop.org/pulseaudio/webrtc-audio-processing.git "$WORK/src-$APM"
cat > "$WORK/cross.ini" <<INI
[binaries]
c = '$TC/aarch64-linux-android29-clang'
cpp = '$TC/aarch64-linux-android29-clang++'
ar = '$TC/llvm-ar'
strip = '$TC/llvm-strip'

[host_machine]
system = 'android'
cpu_family = 'aarch64'
cpu = 'armv8-a'
endian = 'little'
INI
rm -rf "$WORK/build"
export PATH="$NINJA_DIR:$PATH"
python3 "$WORK/meson-$MESON/meson.py" setup "$WORK/build" "$WORK/src-$APM" --cross-file "$WORK/cross.ini" --buildtype=release \
  -Ddefault_library=static -Dgnustl=disabled -Dneon=enabled -Db_staticpic=true -Dcpp_args=-ffunction-sections -Dc_args=-ffunction-sections >/dev/null
ninja -C "$WORK/build" >/dev/null
rm -rf "$OUT"
mkdir -p "$OUT/lib" "$OUT/include"
{
  echo "CREATE $OUT/lib/libwebrtc-apm.a"
  find "$WORK/build" -name '*.a' | sort | sed 's/^/ADDLIB /'
  echo SAVE
  echo END
} | "$TC/llvm-ar" -M
cp -r "$WORK/src-$APM/webrtc" "$OUT/include/"
find "$OUT/include" -type f ! -name '*.h' ! -name '*.inc' -delete
absl="$(find "$WORK/src-$APM/subprojects" -maxdepth 1 -type d -name 'abseil-cpp-*' | head -1)"
(cd "$absl" && find absl \( -name '*.h' -o -name '*.inc' \) -exec cp --parents {} "$OUT/include/" \;)
cp "$WORK/src-$APM/COPYING" "$OUT/COPYING"
cp "$WORK/src-$APM/webrtc/PATENTS" "$OUT/PATENTS" 2>/dev/null || true
echo "webrtc-audio-processing $APM in $OUT: $(du -h "$OUT/lib/libwebrtc-apm.a" | cut -f1)"
