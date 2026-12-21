#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$ROOT/app/src/main/jniLibs/arm64-v8a"

LLAMA_COMMIT=f8b8b0d8b33da7f55ac585572a6a87d4c40fedad
CL_HEADERS_COMMIT=669be0b6da0d23988025586045d9514d5a893bcd
CL_LOADER_COMMIT=4b6bc7b2b787d5f706287d19f081346a63205c55
CMAKE_VERSION=3.22.1

NDK_VERSION="$(sed -n 's/^NDK_VERSION=//p' "$ROOT/scripts/fetch-proot.sh")"
SDK="${ANDROID_HOME:-$(sed -n 's/^sdk\.dir=//p' "$ROOT/local.properties" 2>/dev/null)}"
NDK="$SDK/ndk/$NDK_VERSION"
[ -d "$NDK" ] || { echo "no NDK at $NDK; install ndk;$NDK_VERSION with sdkmanager" >&2; exit 1; }
CMAKE="$SDK/cmake/$CMAKE_VERSION/bin"
[ -x "$CMAKE/cmake" ] || { echo "no cmake at $SDK/cmake/$CMAKE_VERSION; install cmake;$CMAKE_VERSION with sdkmanager" >&2; exit 1; }
STRIP="$(ls "$NDK"/toolchains/llvm/prebuilt/*/bin/llvm-strip | head -1)"

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
SRC="$WORK/llama.cpp"
echo "fetching llama.cpp $LLAMA_COMMIT"
git init -q "$SRC"
git -C "$SRC" fetch -q --depth 1 https://github.com/ggml-org/llama.cpp.git "$LLAMA_COMMIT"
git -C "$SRC" checkout -q FETCH_HEAD
[ "$(git -C "$SRC" rev-parse HEAD)" = "$LLAMA_COMMIT" ] || { echo "llama.cpp: not commit $LLAMA_COMMIT" >&2; exit 1; }

fetch() {
  git init -q "$2"
  git -C "$2" fetch -q --depth 1 "$1" "$3"
  git -C "$2" checkout -q FETCH_HEAD
  [ "$(git -C "$2" rev-parse HEAD)" = "$3" ] || { echo "$1: not commit $3" >&2; exit 1; }
}
fetch https://github.com/KhronosGroup/OpenCL-Headers.git "$WORK/OpenCL-Headers" "$CL_HEADERS_COMMIT"
fetch https://github.com/KhronosGroup/OpenCL-ICD-Loader.git "$WORK/OpenCL-ICD-Loader" "$CL_LOADER_COMMIT"

TOOLCHAIN=(-G Ninja -DCMAKE_MAKE_PROGRAM="$CMAKE/ninja" -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake"
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-28 -DCMAKE_BUILD_TYPE=Release)
echo "building the OpenCL loader to link against"
"$CMAKE/cmake" -S "$WORK/OpenCL-ICD-Loader" -B "$WORK/loader" "${TOOLCHAIN[@]}" -DANDROID_STL=c++_shared -DBUILD_TESTING=OFF \
  -DOPENCL_ICD_LOADER_HEADERS_DIR="$WORK/OpenCL-Headers" >"$WORK/build.log" 2>&1 &&
  "$CMAKE/cmake" --build "$WORK/loader" >>"$WORK/build.log" 2>&1 || { tail -30 "$WORK/build.log" >&2; exit 1; }

MAP="-ffile-prefix-map=$WORK=/build -ffile-prefix-map=$NDK=/ndk"
COMMON=("${TOOLCHAIN[@]}" -DGGML_NATIVE=OFF -DGGML_OPENMP=OFF -DBUILD_SHARED_LIBS=OFF -DLLAMA_CURL=OFF -DLLAMA_OPENSSL=OFF)
build() {
  echo "building llama-server ($1, $2)"
  local flags="-march=$2 $MAP"
  "$CMAKE/cmake" -S "$SRC" -B "$WORK/$1" "${COMMON[@]}" -DCMAKE_C_FLAGS="$flags" -DCMAKE_CXX_FLAGS="$flags" "${@:3}" >>"$WORK/build.log" 2>&1 &&
    "$CMAKE/cmake" --build "$WORK/$1" -j "$(nproc)" --target llama-server >>"$WORK/build.log" 2>&1 || { tail -30 "$WORK/build.log" >&2; exit 1; }
}
build cpu armv8.2-a+dotprod+i8mm
build compat armv8-a
build gpu armv8.2-a+dotprod -DGGML_OPENCL=ON -DGGML_OPENCL_USE_ADRENO_KERNELS=ON -DGGML_OPENCL_EMBED_KERNELS=ON \
  -DOpenCL_INCLUDE_DIR="$WORK/OpenCL-Headers" -DOpenCL_LIBRARY="$WORK/loader/libOpenCL.so"

mkdir -p "$OUT"
"$STRIP" -o "$OUT/libllama-server.so" "$WORK/cpu/bin/llama-server"
"$STRIP" -o "$OUT/libllama-server-compat.so" "$WORK/compat/bin/llama-server"
"$STRIP" -o "$OUT/libllama-server-gpu.so" "$WORK/gpu/bin/llama-server"
shasum -a 256 "$ROOT/scripts/fetch-llama.sh" | cut -d' ' -f1 >"$OUT/.llama-source"
ls -l "$OUT"/libllama-server*.so
