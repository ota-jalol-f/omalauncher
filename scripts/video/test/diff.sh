#!/bin/bash
cd /work
gcc -O1 -g -std=gnu11 -fPIC -shared -fvisibility=hidden -o /tmp/omalauncher_drv_video.so src/*.c $(pkg-config --cflags libva libdrm) -lpthread 2>/dev/null
gcc -O1 -o /tmp/server test/server.c $(pkg-config --cflags --libs libavcodec libavutil) -lpthread 2>/dev/null
export LIBVA_DRIVERS_PATH=/tmp LIBVA_DRIVER_NAME=omalauncher OMALAUNCHER_VIDEO=/tmp/blind OMALAUNCHER_VIDEO_TEST=1
DUMP=/tmp/dump /tmp/server /tmp/blind 2>/dev/null & sleep 0.3
ffmpeg -v error -hwaccel vaapi -hwaccel_device /dev/dri/renderD128 -hwaccel_output_format vaapi -i /clips/$1 -vf hwdownload,format=${3:-nv12} -f null - 2>&1 | sort | uniq -c | head -5
trace() { ffmpeg -v verbose "$@" -c copy -bsf:v trace_headers -f null - 2>&1 | grep trace_headers | sed -E 's/.*\] //' ; }
trace -i /clips/$1 > /tmp/a; trace -f obu -i /tmp/dump > /tmp/b
split() { awk -v f="$1" '/^(Frame Header|Frame|Sequence)/{n++} {gsub(/^[0-9]+ +/,""); print > ("/tmp/" f n)}' "$2"; }
grep -nE "^(Frame|Tile|Seq|Temporal|[A-Z][a-z]+ .*Header)" /tmp/a | head -12; echo ---; grep -nE "^(Frame|Tile|Seq|Temporal|[A-Z][a-z]+ .*Header)" /tmp/b | head -12
echo; pick() { awk -v want=$2 '/^Frame( Header)?$/{n++} n==want' $1 | sed -E 's/^[0-9]+ +//; s/ +/ /g' ; }
diff <(pick /tmp/a $2) <(pick /tmp/b $2) | head -${LINES_MAX:-60}
