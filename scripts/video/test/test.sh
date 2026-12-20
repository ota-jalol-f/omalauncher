#!/bin/bash
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
docker build -q -t oma-video-test "$here/test" > /dev/null
mkdir -p "$here/../../bench/video/clips"
docker run --rm --device /dev/dri/renderD128 -v "$here:/work:ro" -v "$here/../../bench/video/clips:/clips" oma-video-test bash /work/test/run.sh "$@"
