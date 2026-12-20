#!/bin/bash
set -u
cd /work
cc=(gcc -O2 -g -std=gnu11 -fPIC -Wall -Wextra -Wno-unused-parameter)
"${cc[@]}" -shared -fvisibility=hidden -o /tmp/omalauncher_drv_video.so src/*.c $(pkg-config --cflags libva libdrm) -lpthread || exit 1
"${cc[@]}" -o /tmp/server test/server.c $(pkg-config --cflags --libs libavcodec libavutil) -lpthread 2>&1 | grep -E "error" 
export LIBVA_DRIVERS_PATH=/tmp LIBVA_DRIVER_NAME=omalauncher OMALAUNCHER_VIDEO=/tmp/video OMALAUNCHER_VIDEO_TEST=1
/tmp/server /tmp/video 2>/tmp/server.log &
DUMP=/tmp/dump /tmp/server /tmp/blind 2>/dev/null &
sleep 0.3
mkdir -p /clips
src="-f lavfi -i testsrc2=s=1280x720:r=30:d=3,noise=alls=12:allf=t"
clip() { [ -f "/clips/$1" ] || ffmpeg -v error -y ${S:-$src} "${@:2}" "/clips/$1"; }
clip h264_high.mp4 -pix_fmt yuv420p -c:v libx264 -preset medium -bf 3 -refs 4
clip h264_main_cavlc.mp4 -pix_fmt yuv420p -c:v libx264 -profile:v main -x264-params cabac=0:bframes=2:weightp=2
clip h264_baseline.mp4 -pix_fmt yuv420p -c:v libx264 -profile:v baseline -refs 3
clip h264_cqm.mp4 -pix_fmt yuv420p -c:v libx264 -x264-params cqm=jvt:slices=4
clip h264_mbaff.mp4 -pix_fmt yuv420p -c:v libx264 -x264-params tff=1 -flags +ildct+ilme
S="-f lavfi -i testsrc2=s=854x482:r=30:d=2" clip h264_odd.mp4 -pix_fmt yuv420p -c:v libx264 -bf 2
S="-f lavfi -i testsrc2=s=1920x1080:r=30:d=2" clip h264_1080.mp4 -pix_fmt yuv420p -c:v libx264 -bf 3
clip hevc.mp4 -pix_fmt yuv420p -c:v libx265 -x265-params log-level=error
clip hevc10.mp4 -pix_fmt yuv420p10le -c:v libx265 -x265-params log-level=error
S="-f lavfi -i testsrc2=s=1920x1080:r=30:d=2" clip hevc_1080.mp4 -pix_fmt yuv420p -c:v libx265 -x265-params log-level=error
clip vp9.webm -pix_fmt yuv420p -c:v libvpx-vp9 -b:v 1M -auto-alt-ref 1 -lag-in-frames 25 -cpu-used 6
clip vp9_10.webm -pix_fmt yuv420p10le -profile:v 2 -c:v libvpx-vp9 -b:v 1M -auto-alt-ref 1 -lag-in-frames 25 -cpu-used 6
clip av1_svt.mp4 -pix_fmt yuv420p -c:v libsvtav1 -preset 8 -crf 35
clip av1_svt10.mp4 -pix_fmt yuv420p10le -c:v libsvtav1 -preset 8 -crf 35
S="-f lavfi -i testsrc2=s=640x360:r=30:d=2,noise=alls=8:allf=t" clip av1_aom.mp4 -pix_fmt yuv420p -c:v libaom-av1 -cpu-used 4 -crf 35 -b:v 0 -lag-in-frames 25 -row-mt 1
S="-f lavfi -i mandelbrot=s=1280x720:r=30,trim=duration=2" clip av1_zoom.mp4 -pix_fmt yuv420p -c:v libaom-av1 -cpu-used 4 -crf 30 -b:v 0 -tiles 2x2
S="-f lavfi -i testsrc2=s=1920x1080:r=30:d=2" clip av1_1080.mp4 -pix_fmt yuv420p -c:v libsvtav1 -preset 8 -crf 35
small="-f lavfi -i testsrc2=s=640x360:r=30:d=2,noise=alls=10:allf=t"
aom() { S="${A:-$small}" clip "$1" -pix_fmt yuv420p -c:v libaom-av1 -cpu-used 5 -crf 35 -b:v 0 "${@:2}"; }
aom av1x_grain.mp4 -denoise-noise-level 25
aom av1x_screen.mp4 -aom-params tune-content=screen:enable-palette=1:enable-intrabc=1
aom av1x_lossless.mp4 -aom-params lossless=1
aom av1x_tiles.mp4 -tile-columns 2 -tile-rows 1 -aom-params sb-size=64
aom av1x_sb128.mp4 -aom-params sb-size=128:enable-restoration=1
aom av1x_aq.mp4 -aom-params aq-mode=1:deltaq-mode=1:enable-qm=1
A="-f lavfi -i testsrc2=s=1280x720:r=30:d=8" aom av1x_long.mp4 -lag-in-frames 48 -cpu-used 8
A="-f lavfi -i testsrc2=s=638x358:r=30:d=2" aom av1x_odd.mp4
for f in /clips/*; do
  n=$(basename "$f")
  case ${1:-} in "") ;; *) [[ $n == $1* ]] || continue ;; esac
  fmt=nv12; [[ $n == *10.* ]] && fmt=p010le
  timeout 120 ffmpeg -v error -i "$f" -pix_fmt $fmt -fps_mode passthrough -f framemd5 - 2>/dev/null | grep -v '^#' | awk '{print $NF}' > /tmp/sw
  [[ $n == h264* ]] || timeout 120 ffmpeg -v error -hwaccel vaapi -hwaccel_device /dev/dri/renderD128 -hwaccel_output_format vaapi -i "$f" -vf hwdownload,format=$fmt -fps_mode passthrough -f framemd5 - 2>/tmp/err | grep -v '^#' | awk '{print $NF}' > /tmp/hw
  if [[ $n == h264* ]]; then
    rm -f /tmp/dump
    size=$(ffprobe -v error -select_streams v -show_entries stream=width,height -of csv=p=0 "$f")
    OMALAUNCHER_VIDEO=/tmp/blind timeout 120 ffmpeg -v error -hwaccel vaapi -hwaccel_device /dev/dri/renderD128 -hwaccel_output_format vaapi -i "$f" -vf hwdownload,format=$fmt -f null - 2>/tmp/err
    timeout 120 ffmpeg -v error -f h264 -i /tmp/dump -vf crop=${size/,/:}:0:0 -pix_fmt $fmt -fps_mode passthrough -f framemd5 - 2>>/tmp/err | grep -v '^#' | awk '{print $NF}' > /tmp/hw
  fi
  same=$(paste /tmp/sw /tmp/hw | awk '$1==$2' | wc -l)
  echo "$n software $(wc -l < /tmp/sw) hardware $(wc -l < /tmp/hw) same $same $(sort /tmp/err | uniq -c | head -3 | tr '\n' ' ' | cut -c1-220)"
done
sort /tmp/server.log | uniq -c | head -${LINES_OF_LOG:-20}
