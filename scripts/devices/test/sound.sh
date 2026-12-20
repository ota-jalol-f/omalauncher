#!/bin/sh
# Plays and records through the launcher's sound card with ALSA's and PulseAudio's own tools. Needs Docker.
set -eu
cd "$(dirname "$0")"
docker build -q -t oma-sound . > /dev/null
docker run --rm --security-opt seccomp=unconfined -v "$PWD/../../..:/src:ro" oma-sound sh /src/scripts/devices/test/inside.sh "$@"
