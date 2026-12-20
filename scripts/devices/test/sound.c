#define _GNU_SOURCE
#include <jni.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#define FN(name) Java_dev_omalauncher_linux_SoundCard_##name
jboolean FN(listen)(JNIEnv *, jclass, jstring);
jlong FN(nextPlayback)(JNIEnv *, jclass);
jint FN(rate)(JNIEnv *, jclass, jlong);
jint FN(period)(JNIEnv *, jclass, jlong);
jint FN(pull)(JNIEnv *, jclass, jlong, jobject, jint, jint);
jboolean FN(resumed)(JNIEnv *, jclass, jlong, jint);
void FN(leave)(JNIEnv *, jclass, jlong);
jboolean FN(recordingChanged)(JNIEnv *, jclass, jboolean);
void FN(push)(JNIEnv *, jclass, jbyteArray, jint);

static const char *chars(JNIEnv *e, jstring s, jboolean *c) { return (const char *) s; }
static void freed(JNIEnv *e, jstring s, const char *c) {}
static void *address(JNIEnv *e, jobject b) { return b; }
static void region(JNIEnv *e, jbyteArray a, jsize at, jsize n, jbyte *to) { memcpy(to, (char *) a + at, (size_t) n); }
static struct JNINativeInterface_ table = {.GetStringUTFChars = chars, .ReleaseStringUTFChars = freed, .GetDirectBufferAddress = address, .GetByteArrayRegion = region};
static JNIEnv env = &table;
static const char *out;
static _Atomic int recording;

static void until(struct timespec *t, long ns) {
    t->tv_nsec += ns;
    while (t->tv_nsec >= 1000000000L) t->tv_sec++, t->tv_nsec -= 1000000000L;
    clock_nanosleep(CLOCK_MONOTONIC, TIMER_ABSTIME, t, NULL);
}

static void *play(void *arg) {
    jlong s = (jlong) arg;
    static int count;
    char path[256];
    snprintf(path, sizeof path, "%s.%d.%d", out, count++, FN(rate)(&env, 0, s));
    FILE *f = fopen(path, "wb");
    float chunk[480 * 2];
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    long step = 480L * 1000000000L / FN(rate)(&env, 0, s);
    while (1) {
        int n = FN(pull)(&env, 0, s, (jobject) chunk, 480, 960);
        if (n == 0) {
            if (!FN(resumed)(&env, 0, s, 300)) break;
            clock_gettime(CLOCK_MONOTONIC, &t);
            continue;
        }
        fwrite(chunk, 8, (size_t) n, f);
        until(&t, step);
    }
    fclose(f);
    FN(leave)(&env, 0, s);
    return NULL;
}

static void *players(void *unused) {
    while (1) {
        pthread_t t;
        pthread_create(&t, NULL, play, (void *) FN(nextPlayback)(&env, 0));
        pthread_detach(t);
    }
}

static void *watcher(void *unused) {
    while (1) {
        recording = FN(recordingChanged)(&env, 0, (jboolean) recording);
        fprintf(stderr, "recording %d\n", recording);
    }
}

int main(int argc, char **argv) {
    out = argv[2];
    if (!FN(listen)(&env, 0, (jstring) argv[1])) return 1;
    pthread_t a, b;
    pthread_create(&a, NULL, players, NULL);
    pthread_create(&b, NULL, watcher, NULL);
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    static short voice = 0;
    while (1) {
        short heard[480];
        until(&t, 10000000);
        if (!recording) {
            voice = 0;
            continue;
        }
        for (int i = 0; i < 480; i++) heard[i] = voice++;
        FN(push)(&env, 0, (jbyteArray) heard, sizeof heard);
    }
}
