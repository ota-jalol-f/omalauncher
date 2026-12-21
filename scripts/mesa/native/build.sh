#!/bin/bash
set -euo pipefail
MESA=mesa-26.3.2
recipe="$(cd "$(dirname "$0")" && pwd)"
work="${MESA_WORK:-$recipe/../../../bench/mesa}"
mkdir -p "$work"
work="$(cd "$work" && pwd)"
[ -d "$work/$MESA" ] || {
  git clone -q --depth 1 -b "$MESA" https://gitlab.freedesktop.org/mesa/mesa.git "$work/$MESA"
  for patch in "$recipe"/*.patch; do git -C "$work/$MESA" apply "$patch"; done
}
docker build -q -t oma-mesa "$recipe"
mkdir -p "$work/build-$MESA" "$work/ccache" "$work/out"
docker run --rm -u "$(id -u):$(id -g)" -e HOME=/tmp -v "$work/$MESA:/src" -v "$work/build-$MESA:/build" -v "$work/ccache:/ccache" \
  -v "$work/out:/out" -v "$recipe:/recipe:ro" oma-mesa bash /recipe/compile.sh
asset="$recipe/../../../app/src/main/assets/mesa-native/mesa.tar.xz"
mkdir -p "$(dirname "$asset")"
tar -C "$work/out/usr/local/omalauncher-gpu" --sort=name --mtime=@0 --owner=0 --group=0 --numeric-owner -cf - lib share | xz -9e -T1 > "$asset"
echo "NativeMesa.SHA256 = $(sha256sum "$asset" | cut -d' ' -f1)"
