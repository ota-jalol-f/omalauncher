#!/bin/bash
set -euo pipefail
export CCACHE_DIR=/ccache
git config --global --add safe.directory '*'
cpu='-march=armv8.2-a+crypto -mtune=cortex-x1 -fno-semantic-interposition'
[ -f /build/build.ninja ] || meson setup /build /src --cross-file /recipe/cross.ini --prefix=/usr/local/omalauncher-gpu --libdir=lib \
  -Dbuildtype=release -Doptimization=3 -Db_ndebug=true -Dc_args="$cpu" -Dcpp_args="$cpu" \
  -Dplatforms=wayland,x11 -Dvulkan-drivers=freedreno -Dfreedreno-kmds=msm,kgsl -Dgallium-drivers=zink \
  -Degl=enabled -Dgbm=enabled -Dgles1=disabled -Dgles2=enabled -Dopengl=true -Dglvnd=enabled -Dglx=dri \
  -Dllvm=disabled -Dgallium-va=disabled -Dvideo-codecs=[] -Dtools=[] -Dbuild-tests=false -Ddisplay-info=disabled -Dvulkan-layers=[]
ninja -C /build
rm -rf /out/*
DESTDIR=/out ninja -C /build install > /dev/null
find /out -name '*.so*' -type f -exec aarch64-linux-gnu-strip --strip-unneeded {} +
