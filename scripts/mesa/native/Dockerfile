FROM debian:trixie
RUN dpkg --add-architecture arm64 && apt-get update && apt-get install -y --no-install-recommends \
  ca-certificates git python3 python3-mako python3-yaml python3-packaging python3-pip pkg-config ninja-build flex bison glslang-tools \
  gcc g++ gcc-aarch64-linux-gnu g++-aarch64-linux-gnu binutils-aarch64-linux-gnu libwayland-bin wayland-protocols xz-utils ccache \
  libdrm-dev:arm64 libwayland-dev:arm64 libwayland-egl-backend-dev:arm64 libx11-dev:arm64 libx11-xcb-dev:arm64 libxext-dev:arm64 libxfixes-dev:arm64 \
  libxrandr-dev:arm64 libxcb1-dev:arm64 libxcb-dri3-dev:arm64 libxcb-present-dev:arm64 libxcb-shm0-dev:arm64 libxcb-xfixes0-dev:arm64 \
  libxcb-randr0-dev:arm64 libxcb-sync-dev:arm64 libxcb-keysyms1-dev:arm64 libxshmfence-dev:arm64 libxxf86vm-dev:arm64 libxcb-glx0-dev:arm64 \
  zlib1g-dev:arm64 libzstd-dev:arm64 libexpat1-dev:arm64 libglvnd-dev:arm64 libudev-dev:arm64 libdisplay-info-dev:arm64 \
  && pip3 install --break-system-packages 'meson==1.12.1'
RUN apt-get install -y --no-install-recommends libexpat1-dev libffi-dev && git clone -q --depth 1 -b 1.26.0 https://gitlab.freedesktop.org/wayland/wayland.git /tmp/w \
  && meson setup /tmp/wb /tmp/w --prefix=/usr/local -Dlibraries=false -Dtests=false -Ddocumentation=false -Ddtd_validation=false && ninja -C /tmp/wb install \
  && ln -sf /usr/local/bin/wayland-scanner /usr/bin/wayland-scanner && rm -rf /tmp/w /tmp/wb
