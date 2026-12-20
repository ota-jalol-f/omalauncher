#include <android/log.h>
#include <errno.h>
#include <jni.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>
#include "decoder.h"
#include "videodevice.h"

#define TAG "videodecode"
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define SURFACES 128
#define WAITING 256

struct surface {
    struct wire_surface about;
    struct target target;
};

struct session {
    int sock;
    struct wire_open open;
    struct decoder *decoder;
    atomic_int stop;
    pthread_mutex_t lock, sending;
    struct surface surfaces[SURFACES];
    struct { uint64_t seq; uint32_t surface; } waiting[WAITING];
    uint64_t shown;
};

static int read_all(int sock, void *into, size_t n, int *fd) {
    char *at = into;
    while (n) {
        char room[CMSG_SPACE(sizeof(int))];
        struct iovec part = {at, n};
        struct msghdr m = {.msg_iov = &part, .msg_iovlen = 1, .msg_control = room, .msg_controllen = sizeof room};
        ssize_t got = recvmsg(sock, &m, MSG_CMSG_CLOEXEC);
        if (got < 0 && errno == EINTR) continue;
        if (got <= 0) return 0;
        struct cmsghdr *c = CMSG_FIRSTHDR(&m);
        if (c && c->cmsg_type == SCM_RIGHTS) {
            int arrived;
            memcpy(&arrived, CMSG_DATA(c), sizeof arrived);
            if (fd && *fd < 0) *fd = arrived;
            else close(arrived);
        }
        at += got;
        n -= (size_t) got;
    }
    return 1;
}

static int skip(int sock, size_t n) {
    char room[4096];
    while (n) {
        size_t part = n < sizeof room ? n : sizeof room;
        if (!read_all(sock, room, part, NULL)) return 0;
        n -= part;
    }
    return 1;
}

static void answer(struct session *s, uint64_t seq, uint32_t surface, int ok) {
    struct { struct wire_head head; struct wire_done done; } m = {{WIRE_DONE, sizeof m.done}, {seq, surface, (uint32_t) ok}};
    pthread_mutex_lock(&s->sending);
    if (send(s->sock, &m, sizeof m, MSG_NOSIGNAL) != (ssize_t) sizeof m) atomic_store(&s->stop, 1);
    pthread_mutex_unlock(&s->sending);
}

static void surface_free(struct surface *f) {
    if (f->about.size) target_close(&f->target);
    *f = (struct surface) {0};
}

static int surface_take(struct session *s, const struct wire_surface *about, int fd) {
    struct surface f = {
        .about = *about,
        .target = {.fd = fd, .size = about->size, .width = about->width, .height = about->height, .stride = about->stride, .uv_offset = about->uv_offset, .deep = about->format == FORMAT_P010},
    };
    if (!about->size || !target_open(s->decoder, &f.target)) {
        if (about->size) surface_free(&f);
        else close(fd);
        return 0;
    }
    pthread_mutex_lock(&s->lock);
    struct surface *to = NULL;
    for (int i = 0; i < SURFACES && !to; i++) if (s->surfaces[i].about.size && s->surfaces[i].about.id == about->id) to = &s->surfaces[i];
    for (int i = 0; i < SURFACES && !to; i++) if (!s->surfaces[i].about.size) to = &s->surfaces[i];
    if (to) {
        surface_free(to);
        *to = f;
    }
    pthread_mutex_unlock(&s->lock);
    if (!to) surface_free(&f);
    return to != NULL;
}

static struct surface *surface_by(struct session *s, uint32_t id) {
    for (int i = 0; i < SURFACES; i++) if (s->surfaces[i].about.size && s->surfaces[i].about.id == id) return &s->surfaces[i];
    return NULL;
}

static uint32_t waited_for(struct session *s, uint64_t seq) {
    pthread_mutex_lock(&s->lock);
    uint32_t surface = 0;
    if (s->waiting[seq % WAITING].seq == seq) {
        surface = s->waiting[seq % WAITING].surface;
        s->waiting[seq % WAITING].seq = 0;
    }
    pthread_mutex_unlock(&s->lock);
    return surface;
}

static void give_up_before(struct session *s, uint64_t seq) {
    for (int i = 0; i < WAITING; i++) {
        uint64_t old = s->waiting[i].seq;
        if (!old || old >= seq) continue;
        uint32_t surface = waited_for(s, old);
        if (surface) answer(s, old, surface, 0);
    }
}

static void *drain(void *arg) {
    struct session *s = arg;
    while (!atomic_load(&s->stop)) {
        struct next n;
        int kind = decoder_next(s->decoder, &n);
        if (kind == NEXT_BROKEN) {
            atomic_store(&s->stop, 1);
            shutdown(s->sock, SHUT_RDWR);
        }
        if (kind != NEXT_PICTURE) continue;
        uint64_t seq = n.time;
        uint32_t id = waited_for(s, seq);
        pthread_mutex_lock(&s->lock);
        struct surface *to = surface_by(s, id);
        int ok = to && decoder_copy(s->decoder, &n, &to->target);
        pthread_mutex_unlock(&s->lock);
        decoder_done(s->decoder, &n);
        s->shown++;
        if (id) answer(s, seq, id, ok);
        if (s->open.codec == CODEC_VP9 || s->open.codec == CODEC_AV1 || s->open.codec == CODEC_VP8) give_up_before(s, seq);
    }
    return NULL;
}

static int feed(struct session *s, size_t size) {
    struct wire_decode order;
    if (size < sizeof order || !read_all(s->sock, &order, sizeof order, NULL)) return 0;
    size -= sizeof order;
    size_t index;
    uint8_t *to = decoder_room(s->decoder, size, &index, &s->stop);
    if (!to || !read_all(s->sock, to, size, NULL)) return 0;
    if (!(order.flags & DECODE_SILENT)) {
        pthread_mutex_lock(&s->lock);
        s->waiting[order.seq % WAITING].seq = order.seq;
        s->waiting[order.seq % WAITING].surface = order.surface;
        pthread_mutex_unlock(&s->lock);
    }
    if (!decoder_queue(s->decoder, index, size, order.seq)) return 0;
    if (order.flags & DECODE_SILENT) answer(s, order.seq, order.surface, 1);
    return 1;
}

static void close_session(struct session *s) {
    for (int i = 0; i < SURFACES; i++) surface_free(&s->surfaces[i]);
    decoder_close(s->decoder);
    close(s->sock);
    pthread_mutex_destroy(&s->lock);
    pthread_mutex_destroy(&s->sending);
    free(s);
}

static void *serve(void *arg) {
    struct session *s = calloc(1, sizeof *s);
    if (!s) {
        close((int) (intptr_t) arg);
        return NULL;
    }
    s->sock = (int) (intptr_t) arg;
    pthread_mutex_init(&s->lock, NULL);
    pthread_mutex_init(&s->sending, NULL);
    struct wire_head head;
    struct { struct wire_head head; struct wire_opened opened; } hello = {{WIRE_OPEN, sizeof hello.opened}, {0}};
    if (!read_all(s->sock, &head, sizeof head, NULL) || head.type != WIRE_OPEN || head.size != sizeof s->open || !read_all(s->sock, &s->open, sizeof s->open, NULL) || s->open.version != WIRE_VERSION) {
        close_session(s);
        return NULL;
    }
    for (int i = 0; i < CODECS; i++) if (decoder_known(i)) hello.opened.codecs |= 1u << i;
    int decoding = s->open.codec < CODECS;
    if (decoding) s->decoder = decoder_open((int) s->open.codec, s->open.width, s->open.height, (int) s->open.ten_bit, AS_DECODED);
    hello.opened.ok = !decoding || s->decoder;
    pthread_t out;
    if (send(s->sock, &hello, sizeof hello, MSG_NOSIGNAL) != (ssize_t) sizeof hello || !decoding || !hello.opened.ok || pthread_create(&out, NULL, drain, s) != 0) {
        close_session(s);
        return NULL;
    }
    int fd = -1, ok = 1;
    while (ok && !atomic_load(&s->stop) && read_all(s->sock, &head, sizeof head, &fd)) {
        struct wire_surface about;
        uint32_t id;
        if (head.type == WIRE_SURFACE && head.size == sizeof about && fd >= 0) {
            ok = read_all(s->sock, &about, sizeof about, NULL) && surface_take(s, &about, fd);
            fd = -1;
        } else if (head.type == WIRE_FORGET && head.size == sizeof id) {
            ok = read_all(s->sock, &id, sizeof id, NULL);
            pthread_mutex_lock(&s->lock);
            struct surface *gone = surface_by(s, id);
            if (gone) surface_free(gone);
            pthread_mutex_unlock(&s->lock);
        } else if (head.type == WIRE_DECODE) {
            ok = feed(s, head.size);
        } else {
            ok = skip(s->sock, head.size);
        }
    }
    if (fd >= 0) close(fd);
    atomic_store(&s->stop, 1);
    shutdown(s->sock, SHUT_RDWR);
    pthread_join(out, NULL);
    LOGI("closed after %llu pictures", (unsigned long long) s->shown);
    close_session(s);
    return NULL;
}

static void *listen_on(void *arg) {
    int sock = (int) (intptr_t) arg;
    for (;;) {
        int c = accept4(sock, NULL, NULL, SOCK_CLOEXEC);
        if (c < 0) {
            if (errno == EINTR || errno == ECONNABORTED) continue;
            LOGW("accept: %s", strerror(errno));
            close(sock);
            return NULL;
        }
        pthread_t t;
        if (pthread_create(&t, NULL, serve, (void *) (intptr_t) c) == 0) pthread_detach(t);
        else close(c);
    }
}

JNIEXPORT jboolean JNICALL Java_dev_omalauncher_linux_VideoDecoder_device(JNIEnv *env, jclass cls, jstring path) {
    const char *at = (*env)->GetStringUTFChars(env, path, NULL);
    int ok = at && videodevice_listen(at);
    if (at) (*env)->ReleaseStringUTFChars(env, path, at);
    return ok != 0;
}

JNIEXPORT jboolean JNICALL Java_dev_omalauncher_linux_VideoDecoder_listen(JNIEnv *env, jclass cls, jstring path, jobjectArray decoders) {
    for (int i = 0; i < CODECS; i++) {
        jstring name = (*env)->GetObjectArrayElement(env, decoders, i);
        if (!name) continue;
        const char *text = (*env)->GetStringUTFChars(env, name, NULL);
        if (text) decoder_names(i, text);
        if (text) (*env)->ReleaseStringUTFChars(env, name, text);
    }
    struct sockaddr_un at = {.sun_family = AF_UNIX};
    jsize n = (*env)->GetStringUTFLength(env, path);
    if ((size_t) n >= sizeof at.sun_path) return JNI_FALSE;
    (*env)->GetStringUTFRegion(env, path, 0, (*env)->GetStringLength(env, path), at.sun_path);
    unlink(at.sun_path);
    int sock = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    pthread_t t;
    if (sock < 0 || bind(sock, (struct sockaddr *) &at, sizeof at) != 0 || listen(sock, 16) != 0 || pthread_create(&t, NULL, listen_on, (void *) (intptr_t) sock) != 0) {
        LOGW("no video socket: %s", strerror(errno));
        if (sock >= 0) close(sock);
        return JNI_FALSE;
    }
    pthread_detach(t);
    return JNI_TRUE;
}
