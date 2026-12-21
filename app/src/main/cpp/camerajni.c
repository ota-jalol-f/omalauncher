#include <jni.h>
#include <stdlib.h>
#include "cameradevice.h"

#define FN(name) Java_dev_omalauncher_linux_LinuxCamera_##name

static JavaVM *vm;
static jclass feed;
static jmethodID started_method, stopped_method;

static JNIEnv *attached(void) {
    JNIEnv *env = NULL;
    if ((*vm)->GetEnv(vm, (void **) &env, JNI_VERSION_1_6) == JNI_OK) return env;
    return (*vm)->AttachCurrentThread(vm, &env, NULL) == JNI_OK ? env : NULL;
}

static void started(int camera, int width, int height, int fps) {
    JNIEnv *env = attached();
    if (env) (*env)->CallStaticVoidMethod(env, feed, started_method, camera, width, height, fps);
}

static void stopped(int camera) {
    JNIEnv *env = attached();
    if (env) (*env)->CallStaticVoidMethod(env, feed, stopped_method, camera);
}

JNIEXPORT jint JNI_OnLoad(JavaVM *machine, void *reserved) {
    (void) reserved;
    vm = machine;
    JNIEnv *env;
    if ((*vm)->GetEnv(vm, (void **) &env, JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
    jclass local = (*env)->FindClass(env, "dev/omalauncher/linux/LinuxCamera");
    if (!local) {
        (*env)->ExceptionClear(env);
        return JNI_ERR;
    }
    feed = (*env)->NewGlobalRef(env, local);
    started_method = (*env)->GetStaticMethodID(env, feed, "started", "(IIII)V");
    if (!started_method) {
        (*env)->ExceptionClear(env);
        return JNI_ERR;
    }
    stopped_method = (*env)->GetStaticMethodID(env, feed, "stopped", "(I)V");
    if (!stopped_method) {
        (*env)->ExceptionClear(env);
        return JNI_ERR;
    }
    camera_set_hooks((struct camera_hooks) {started, stopped});
    return JNI_VERSION_1_6;
}

JNIEXPORT jboolean JNICALL FN(listen)(JNIEnv *env, jclass type, jstring path, jint minor, jstring name, jintArray sizes) {
    (void) type;
    const char *p = (*env)->GetStringUTFChars(env, path, NULL), *n = (*env)->GetStringUTFChars(env, name, NULL);
    jsize count = (*env)->GetArrayLength(env, sizes);
    jint *s = (*env)->GetIntArrayElements(env, sizes, NULL);
    int ok = p && n && s && camera_listen(p, minor, n, s, count / 2);
    if (s) (*env)->ReleaseIntArrayElements(env, sizes, s, JNI_ABORT);
    if (n) (*env)->ReleaseStringUTFChars(env, name, n);
    if (p) (*env)->ReleaseStringUTFChars(env, path, p);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL FN(picture)(JNIEnv *env, jclass type, jint camera, jobject y, jobject u, jobject v, jint width, jint height, jint y_row, jint uv_row, jint uv_step, jint rotation) {
    (void) type;
    struct camera_picture p = {
        (*env)->GetDirectBufferAddress(env, y), (*env)->GetDirectBufferAddress(env, u), (*env)->GetDirectBufferAddress(env, v),
        width, height, y_row, uv_row, uv_step, rotation,
    };
    if (p.y && p.u && p.v) camera_picture(camera, &p);
}
