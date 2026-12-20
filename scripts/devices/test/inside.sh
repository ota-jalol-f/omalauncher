set -eu
J=$(ls -d /usr/lib/jvm/java-*-openjdk | head -1)/include
mkdir -p /tmp/t /tmp/s/android && cd /tmp/t
printf '#pragma once\n#include <stdio.h>\n#define ANDROID_LOG_WARN 5\n#define ANDROID_LOG_INFO 4\n#define __android_log_print(p,t,...) (fprintf(stderr,"%%s: ",t),fprintf(stderr,__VA_ARGS__),fputc(10,stderr))\n' > /tmp/s/android/log.h
cc -O1 -g -Wall -D_GNU_SOURCE -I/tmp/s -I/src/scripts/devices -I"$J" -I"$J/linux" -o card /src/app/src/main/cpp/sounddevice.c /src/scripts/devices/test/sound.c -lpthread
cc -O1 -g -Wall -shared -fPIC -I/src/scripts/devices -o shim.so /src/scripts/devices/test/shim.c
mkdir -p dir && export SOUND_DIR=$PWD/dir
./card dir heard 2> card.log & CARD=$!
sleep 0.5
run() { LD_PRELOAD=$PWD/shim.so timeout 20 "$@"; }
fail() { echo "FAILED: $1"; tail -5 card.log; exit 1; }
last() { ls -t heard.* | head -1; }
python3 - <<'P'
import random,struct
random.seed(1); n=48000*3
open("s16.raw","wb").write(struct.pack(f"<{n*2}h",*[random.randint(-32768,32767) for _ in range(n*2)]))
open("f32.raw","wb").write(struct.pack(f"<{n*2}f",*[random.uniform(-1,1) for _ in range(n*2)]))
P
same() { python3 - "$1" "$2" "$3" <<'P'
import struct,sys
fmt,a,b=sys.argv[1:]; a=open(a,"rb").read(); b=open(b,"rb").read()
want=[v/32768 for v in struct.unpack(f"<{len(a)//2}h",a)] if fmt=="S16_LE" else struct.unpack(f"<{len(a)//4}f",a)
got=struct.unpack(f"<{len(b)//4}f",b)
ok=len(got)>=len(want) and all(abs(x-y)<1e-6 for x,y in zip(want,got)) and not any(got[len(want):])
print("  frames",len(want)//2,"heard",len(got)//2,"the same" if ok else "DIFFERENT"); sys.exit(not ok)
P
}
echo "== the card"; run aplay -l | grep -q "Android" || fail "aplay -l"; run arecord -l | grep -q Android || fail "arecord -l"
for mode in "" "-M"; do for f in S16_LE FLOAT_LE; do
    file=$([ $f = S16_LE ] && echo s16.raw || echo f32.raw)
    echo "== aplay $mode $f"; start=$(date +%s%N)
    run aplay -q $mode -D hw:0,0 -t raw -f $f -r 48000 -c 2 $file || fail "aplay $mode $f"
    echo "  took $((($(date +%s%N) - start) / 1000000)) ms"; sleep 0.6
    same $f $file "$(last)" || fail "sound $mode $f"
done; done
echo "== small periods"; run aplay -q -D hw:0,0 -t raw -f FLOAT_LE -r 48000 -c 2 --period-size=128 --buffer-size=512 f32.raw || fail "small periods"
echo "== 44100 and mono through plug"; run aplay -q -D plughw:0,0 -t raw -f S16_LE -r 22050 -c 1 -d 1 s16.raw || fail plug
for mode in "" "-M"; do
    echo "== arecord $mode"; run arecord -q $mode -D hw:0,0 -t raw -f S16_LE -r 48000 -c 1 -d 2 rec.raw || fail "arecord $mode"
    python3 - <<'P' || fail "recording"
import struct
d=open("rec.raw","rb").read(); v=struct.unpack(f"<{len(d)//2}h",d)
gaps=sum((b-a)&0xffff!=1 for a,b in zip(v,v[1:])); print("  frames",len(v),"gaps",gaps); raise SystemExit(len(v)<95000 or gaps>0)
P
done
echo "== PulseAudio"
export XDG_RUNTIME_DIR=/tmp/t/run HOME=/tmp/t; mkdir -p run
cat > p.pa <<'P'
load-module module-native-protocol-unix auth-anonymous=1 socket=/tmp/t/run/native
load-module module-alsa-sink device=hw:0,0 sink_name=android tsched=1 tsched_buffer_size=76800 format=float32le rate=48000 channels=2
load-module module-alsa-source device=hw:0,0 source_name=microphone tsched=1 format=s16le rate=48000 channels=1
load-module module-suspend-on-idle timeout=1
set-default-sink android
set-default-source microphone
P
LD_PRELOAD=$PWD/shim.so pulseaudio -n -F p.pa --daemonize=no --use-pid-file=no --exit-idle-time=-1 --disable-shm=yes -v 2> pulse.log & PULSE=$!
sleep 2; export PULSE_SERVER=unix:/tmp/t/run/native
pactl list short sinks | grep -q android || { tail -30 pulse.log; fail "pulse sink"; }
start=$(date +%s%N); pacat --raw --format=float32le --rate=48000 --channels=2 --latency-msec=40 f32.raw || fail pacat
echo "  took $((($(date +%s%N) - start) / 1000000)) ms"
pacat --raw --format=float32le --rate=48000 --channels=2 --latency-msec=40 f32.raw & sleep 1; pactl list sinks | grep -E "State|Latency"; wait $! || true
timeout 2 parec --raw --format=s16le --rate=48000 --channels=1 rec2.raw || true; echo "  recorded $(($(stat -c %s rec2.raw) / 2)) frames"
grep -iE "underrun|xrun|error|fail" pulse.log | sort | uniq -c | head
sleep 2; kill $PULSE; echo "== card log"; tail -4 card.log
python3 - <<'P'
import os,time
t=os.times(); 
P
echo "cpu ticks of the card: $(awk '{print $14+$15}' /proc/$CARD/stat)"; kill $CARD; echo "sound: all good"
