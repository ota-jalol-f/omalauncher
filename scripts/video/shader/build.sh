#!/bin/bash
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
docker run --rm -v "$here:/s:ro" oma-mesa glslangValidator -V --target-env vulkan1.1 --vn nv12_shader -o /dev/stdout /s/nv12.comp | sed -n '/^const/,/};/p' | sed 's/^const/static const/' > "$here/../../../app/src/main/cpp/nv12_shader.h"
