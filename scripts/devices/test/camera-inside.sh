set -eu
mkdir -p /tmp/t /tmp/s/android && cd /tmp/t
printf '#pragma once\n#include <stdio.h>\n#define ANDROID_LOG_WARN 5\n#define ANDROID_LOG_INFO 4\n#define __android_log_print(p,t,...) (fprintf(stderr,"%%s: ",t),fprintf(stderr,__VA_ARGS__),fputc(10,stderr))\n' > /tmp/s/android/log.h
A=/src/app/src/main/cpp
cc -O2 -g -Wall -D_GNU_SOURCE -I/tmp/s -I/src/scripts/devices -I$A -o camera $A/cameradevice.c $A/deviceio.c /src/scripts/devices/test/camera.c -lpthread
cc -O1 -g -Wall -shared -fPIC -I/src/scripts/devices -o vshim.so /src/scripts/devices/test/vshim.c
mkdir -p dir && export VIDEO_DIR=$PWD/dir
for n in 0 1; do
    mknod /dev/video$n c 81 $n 2>/dev/null || touch /dev/video$n
    d=/sys/class/video4linux/video$n; mkdir -p $d
    echo 81:$n > $d/dev; printf "MAJOR=81\nMINOR=$n\nDEVNAME=video$n\n" > $d/uevent; echo $n > $d/index; ln -s /sys/class/video4linux $d/subsystem
    mkdir -p /sys/dev/char; ln -s $d /sys/dev/char/81:$n
done
./camera dir 2> camera.log & HOST=$!
sleep 0.5
run() { LD_PRELOAD=$PWD/vshim.so timeout 30 "$@"; }
fail() { echo "FAILED: $1"; tail -8 camera.log; exit 1; }
echo "== formats"; run v4l2-ctl -d /dev/video0 --info --list-formats-ext | grep -E "Card type|Driver name|\[|Size|Interval" | head -30 || fail formats
echo "== stream 60 frames"; run v4l2-ctl -d /dev/video0 --set-fmt-video=width=1280,height=720,pixelformat=NV12 --stream-mmap=4 --stream-count=60 --stream-to=nv12.raw 2>&1 | tail -2 || fail stream
echo "  got $(( $(stat -c %s nv12.raw 2>/dev/null || echo 0) / (1280 * 720 * 3 / 2) )) frames"
for f in nv12 yuv420p yuyv422; do
    echo "== ffmpeg $f"; run ffmpeg -loglevel error -y -f v4l2 -input_format $f -video_size 1280x720 -i /dev/video0 -frames:v 3 -update 1 /out/camera-$f.png || fail "ffmpeg $f"
done
echo "== ffmpeg 640x480 from the back camera"; run ffmpeg -loglevel error -y -f v4l2 -video_size 640x480 -i /dev/video1 -frames:v 2 -update 1 /out/camera-back.png || fail back
echo "== compliance"; LD_PRELOAD=$PWD/vshim.so timeout 120 stdbuf -oL v4l2-compliance -d /dev/video0 -s10 > compliance.txt 2>&1 || { grep -B3 -E "fail|FAIL" compliance.txt | head -30; fail compliance; }
grep Total compliance.txt
kill $HOST; tail -5 camera.log; echo "camera: done"
