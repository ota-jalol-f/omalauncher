#!/bin/sh
set -eu
cd "$(dirname "$0")"
docker build -q -t oma-sound . > /dev/null
docker run --rm --security-opt seccomp=unconfined -v "$PWD/../../..:/src:ro" oma-sound sh /src/scripts/devices/test/inside.sh "$@"
