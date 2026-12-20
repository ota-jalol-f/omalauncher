#!/bin/bash
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
out="$here/../../app/src/main/assets/video"
docker build -q -t oma-video "$here" > /dev/null
mkdir -p "$out"
docker run --rm -u "$(id -u):$(id -g)" -v "$here:/work:ro" -v "$out:/out" oma-video bash -c \
  'aarch64-linux-gnu-gcc -O2 -s -std=gnu11 -fPIC -Wall -Wextra -Wno-unused-parameter -fvisibility=hidden -shared -Wl,--no-undefined -o /out/omalauncher_drv_video.so /work/src/*.c -lpthread'
ls -la "$out"
