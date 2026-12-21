#!/bin/sh
set -eu
cd "$(dirname "$0")"
docker build -q -t oma-camera camera > /dev/null
docker run --rm --security-opt apparmor=unconfined --tmpfs /sys/dev:rw,mode=1777 --tmpfs /sys/class:rw,mode=1777 -v "$PWD/../../..:/src:ro" -v "${OUT:-/tmp}:/out" oma-camera sh /src/scripts/devices/test/camera-inside.sh "$@"
