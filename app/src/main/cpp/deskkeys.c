#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <linux/input.h>
#include <linux/uinput.h>
#include <poll.h>
#include <stdio.h>
#include <string.h>
#include <sys/ioctl.h>
#include <unistd.h>

#define FN(name) Java_dev_omalauncher_desk_shell_EventNode_##name

JNIEXPORT jint JNICALL FN(open)(JNIEnv *env, jclass cls, jstring path) {
    (void) cls;
    const char *p = (*env)->GetStringUTFChars(env, path, NULL);
    if (!p) return -ENOMEM;
    int fd = open(p, O_RDONLY | O_CLOEXEC | O_NONBLOCK);
    int err = errno;
    (*env)->ReleaseStringUTFChars(env, path, p);
    return fd < 0 ? -err : fd;
}

JNIEXPORT jstring JNICALL FN(describe)(JNIEnv *env, jclass cls, jint fd) {
    (void) cls;
    struct input_id id;
    char name[256] = "";
    if (ioctl(fd, EVIOCGID, &id) < 0 || ioctl(fd, EVIOCGNAME(sizeof name - 1), name) < 0) return NULL;
    char out[sizeof name + 32];
    snprintf(out, sizeof out, "%u:%u:%s", id.vendor, id.product, name);
    for (char *c = out; *c; c++)
        if ((unsigned char) *c > 126) *c = '?';
    return (*env)->NewStringUTF(env, out);
}

#define BIT(bits, n) ((bits)[(n) / 8] & (1 << ((n) % 8)))

JNIEXPORT jboolean JNICALL FN(pointer)(JNIEnv *env, jclass cls, jint fd) {
    (void) env; (void) cls;
    unsigned char rel[REL_MAX / 8 + 1] = {0};
    unsigned char key[KEY_MAX / 8 + 1] = {0};
    if (ioctl(fd, EVIOCGBIT(EV_REL, sizeof rel), rel) < 0 || ioctl(fd, EVIOCGBIT(EV_KEY, sizeof key), key) < 0) return JNI_FALSE;
    return BIT(rel, REL_X) && BIT(rel, REL_Y) && BIT(key, BTN_LEFT) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL FN(grab)(JNIEnv *env, jclass cls, jint fd, jboolean on) {
    (void) env; (void) cls;
    return ioctl(fd, EVIOCGRAB, on ? 1 : 0) < 0 ? -errno : 0;
}

JNIEXPORT jint JNICALL FN(read)(JNIEnv *env, jclass cls, jint fd, jintArray into) {
    (void) cls;
    struct input_event events[32];
    jint keys[64];
    jsize room = (*env)->GetArrayLength(env, into) / 2;
    struct pollfd wait = {.fd = fd, .events = POLLIN};
    int ready = poll(&wait, 1, 300);
    if (ready < 0) return errno == EINTR ? 0 : -errno;
    if (ready == 0) return 0;
    ssize_t got = read(fd, events, sizeof events);
    if (got < 0) return errno == EAGAIN || errno == EINTR ? 0 : -errno;
    int n = 0;
    for (size_t i = 0; i < (size_t) got / sizeof *events && n < room && n < 32; i++) {
        if (events[i].type != EV_KEY) continue;
        keys[2 * n] = events[i].code;
        keys[2 * n + 1] = events[i].value;
        n++;
    }
    (*env)->SetIntArrayRegion(env, into, 0, 2 * n, keys);
    return n;
}

JNIEXPORT jint JNICALL FN(events)(JNIEnv *env, jclass cls, jint fd, jintArray into) {
    (void) cls;
    struct input_event events[64];
    jint out[3 * 64];
    jsize room = (*env)->GetArrayLength(env, into) / 3;
    struct pollfd wait = {.fd = fd, .events = POLLIN};
    int ready = poll(&wait, 1, 300);
    if (ready < 0) return errno == EINTR ? 0 : -errno;
    if (ready == 0) return 0;
    if (wait.revents & (POLLERR | POLLHUP)) return -ENODEV;
    ssize_t got = read(fd, events, sizeof events);
    if (got < 0) return errno == EAGAIN || errno == EINTR ? 0 : -errno;
    int n = 0;
    for (size_t i = 0; i < (size_t) got / sizeof *events && n < room && n < 64; i++) {
        if (events[i].type != EV_KEY && events[i].type != EV_REL && events[i].type != EV_SYN) continue;
        out[3 * n] = events[i].type;
        out[3 * n + 1] = events[i].code;
        out[3 * n + 2] = events[i].value;
        n++;
    }
    (*env)->SetIntArrayRegion(env, into, 0, 3 * n, out);
    return n;
}

JNIEXPORT jint JNICALL FN(create)(JNIEnv *env, jclass cls, jstring name, jint vendor, jint product) {
    (void) cls;
    int fd = open("/dev/uinput", O_WRONLY | O_CLOEXEC);
    if (fd < 0) return -errno;
    struct uinput_setup setup = {.id = {.bustype = BUS_USB, .vendor = (uint16_t) vendor, .product = (uint16_t) product}};
    (*env)->GetStringUTFRegion(env, name, 0, (*env)->GetStringLength(env, name), setup.name);
    int failed = ioctl(fd, UI_SET_EVBIT, EV_KEY) < 0;
    for (int code = KEY_ESC; code <= KEY_COMPOSE; code++)
        if (code != KEY_POWER) failed |= ioctl(fd, UI_SET_KEYBIT, code) < 0;
    failed |= ioctl(fd, UI_DEV_SETUP, &setup) < 0 || ioctl(fd, UI_DEV_CREATE) < 0;
    if (!failed) return fd;
    int err = errno;
    close(fd);
    return -err;
}

JNIEXPORT jint JNICALL FN(write)(JNIEnv *env, jclass cls, jint fd, jint code, jboolean down) {
    (void) env; (void) cls;
    struct input_event events[2] = {
        {.type = EV_KEY, .code = (uint16_t) code, .value = down ? 1 : 0},
        {.type = EV_SYN, .code = SYN_REPORT},
    };
    return write(fd, events, sizeof events) == sizeof events ? 0 : -errno;
}

JNIEXPORT void JNICALL FN(close)(JNIEnv *env, jclass cls, jint fd) {
    (void) env; (void) cls;
    close(fd);
}
