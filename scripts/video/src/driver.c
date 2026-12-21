#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <linux/dma-buf.h>
#include <linux/dma-heap.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/uio.h>
#include <sys/un.h>
#include <time.h>
#include <unistd.h>
#include <va/va_backend.h>
#include <va/va_drmcommon.h>

#include "av1.h"
#include "streams.h"
#include "wire.h"

#define EXPORT __attribute__((visibility("default")))
#define ALIGNED(n, to) (((n) + (to) - 1) & ~((to) - 1))
#define FOURCC(a, b, c, d) ((uint32_t) (a) | (uint32_t) (b) << 8 | (uint32_t) (c) << 16 | (uint32_t) (d) << 24)
#define DRM_R8 FOURCC('R', '8', ' ', ' ')
#define DRM_GR88 FOURCC('G', 'R', '8', '8')
#define DRM_R16 FOURCC('R', '1', '6', ' ')
#define DRM_GR1616 FOURCC('G', 'R', '3', '2')
#define PICTURE_WAIT_S 3
#define MAX_PROFILES 10

enum { CONFIGS, CONTEXTS, SURFACES, BUFFERS, IMAGES, KINDS };

struct config {
    VAProfile profile;
    int codec;
};

struct surface {
    VASurfaceID id;
    int fd, width, height, format, users, gone;
    uint32_t stride, uv_offset;
    size_t size;
    uint8_t *map;
    uint64_t seq;
    int busy, failed, exported;
    struct context *owner;
};

struct buffer {
    VABufferType type;
    unsigned size, count;
    uint8_t *data;
    struct surface *of;
};

struct image {
    VAImage va;
};

struct context {
    struct config config;
    int width, height, sock, dead, reorders;
    pthread_t reader;
    pthread_mutex_t sending;
    struct surface *target;
    struct picture picture;
    struct buffer *pic, *matrix;
    struct slice *slices;
    int slice_count, slice_cap;
    uint8_t *data, *unit, *scratch;
    size_t data_size, data_cap, unit_cap, unit_size;
    uint8_t known[KNOWN_ROOM];
    size_t known_size;
    struct av1_state av1;
    struct surface *half;
    uint64_t seq;
    VASurfaceID *told;
    int told_count, told_cap;
    struct driver *drv;
};

struct table {
    void **at;
    int count;
};

struct driver {
    pthread_mutex_t lock;
    pthread_cond_t done;
    struct table tables[KINDS];
    uint32_t codecs;
    VAProfile profiles[MAX_PROFILES];
    int profile_count, log, waits, always;
};

static const struct { VAProfile profile; int codec, ten_bit; } supported[] = {
    {VAProfileH264ConstrainedBaseline, CODEC_H264, 0}, {VAProfileH264Main, CODEC_H264, 0}, {VAProfileH264High, CODEC_H264, 0},
    {VAProfileHEVCMain, CODEC_HEVC, 0}, {VAProfileHEVCMain10, CODEC_HEVC, 1}, {VAProfileVP9Profile0, CODEC_VP9, 0}, {VAProfileVP9Profile2, CODEC_VP9, 1},
    {VAProfileAV1Profile0, CODEC_AV1, 0},
};

static struct driver *driver_of(VADriverContextP ctx) {
    return ctx->pDriverData;
}

static void say(struct driver *d, const char *format, ...) {
    if (!d->log) return;
    va_list args;
    va_start(args, format);
    fputs("omalauncher-video: ", stderr);
    vfprintf(stderr, format, args);
    fputc('\n', stderr);
    va_end(args);
}

static unsigned add(struct driver *d, int kind, void *item) {
    struct table *t = &d->tables[kind];
    int i = 0;
    while (i < t->count && t->at[i]) i++;
    if (i == t->count) {
        void **more = realloc(t->at, sizeof(void *) * (size_t) (t->count + 64));
        if (!more) return VA_INVALID_ID;
        memset(more + t->count, 0, sizeof(void *) * 64);
        t->at = more;
        t->count += 64;
    }
    t->at[i] = item;
    return (unsigned) (kind + 1) << 24 | (unsigned) i;
}

static void *find(struct driver *d, int kind, unsigned id) {
    unsigned i = id & 0xffffff;
    return id >> 24 == (unsigned) kind + 1 && i < (unsigned) d->tables[kind].count ? d->tables[kind].at[i] : NULL;
}

static void *take(struct driver *d, int kind, unsigned id) {
    void *item = find(d, kind, id);
    if (item) d->tables[kind].at[id & 0xffffff] = NULL;
    return item;
}

static int send_all(int sock, struct iovec *parts, int count, int fd) {
    union {
        struct cmsghdr head;
        char room[CMSG_SPACE(sizeof(int))];
    } control;
    while (count) {
        struct msghdr m = {.msg_iov = parts, .msg_iovlen = (size_t) count};
        if (fd >= 0) {
            m.msg_control = control.room;
            m.msg_controllen = sizeof control.room;
            struct cmsghdr *c = CMSG_FIRSTHDR(&m);
            *c = (struct cmsghdr) {.cmsg_level = SOL_SOCKET, .cmsg_type = SCM_RIGHTS, .cmsg_len = CMSG_LEN(sizeof(int))};
            memcpy(CMSG_DATA(c), &fd, sizeof fd);
        }
        ssize_t n = sendmsg(sock, &m, MSG_NOSIGNAL);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) return 0;
        fd = -1;
        while (count && (size_t) n >= parts->iov_len) {
            n -= (ssize_t) parts->iov_len;
            parts++;
            count--;
        }
        if (count) {
            parts->iov_base = (char *) parts->iov_base + n;
            parts->iov_len -= (size_t) n;
        }
    }
    return 1;
}

static int read_all(int sock, void *into, size_t n) {
    char *at = into;
    while (n) {
        ssize_t got = read(sock, at, n);
        if (got < 0 && errno == EINTR) continue;
        if (got <= 0) return 0;
        at += got;
        n -= (size_t) got;
    }
    return 1;
}

static int tell(int sock, uint32_t type, void *body, size_t size, void *data, size_t data_size, int fd) {
    struct wire_head head = {type, (uint32_t) (size + data_size)};
    struct iovec parts[3] = {{&head, sizeof head}, {body, size}, {data, data_size}};
    return send_all(sock, parts, data_size ? 3 : 2, fd);
}

static int dial(const struct wire_open *open, struct wire_opened *answer) {
    const char *dir = getenv("XDG_RUNTIME_DIR"), *path = getenv("OMALAUNCHER_VIDEO");
    struct sockaddr_un to = {.sun_family = AF_UNIX};
    int n = path ? snprintf(to.sun_path, sizeof to.sun_path, "%s", path) : snprintf(to.sun_path, sizeof to.sun_path, "%s/%s", dir ? dir : "/run", WIRE_SOCKET);
    if (n < 0 || (size_t) n >= sizeof to.sun_path) return -1;
    int sock = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (sock < 0) return -1;
    struct timeval patience = {.tv_sec = PICTURE_WAIT_S};
    setsockopt(sock, SOL_SOCKET, SO_RCVTIMEO, &patience, sizeof patience);
    struct wire_head head;
    if (connect(sock, (struct sockaddr *) &to, sizeof to) == 0 && tell(sock, WIRE_OPEN, (void *) open, sizeof *open, NULL, 0, -1) &&
        read_all(sock, &head, sizeof head) && head.type == WIRE_OPEN && head.size == sizeof *answer && read_all(sock, answer, sizeof *answer)) {
        patience.tv_sec = 0;
        setsockopt(sock, SOL_SOCKET, SO_RCVTIMEO, &patience, sizeof patience);
        return sock;
    }
    close(sock);
    return -1;
}

static void surface_drop(struct surface *s) {
    if (--s->users) return;
    if (s->map) munmap(s->map, s->size);
    if (s->fd >= 0) close(s->fd);
    free(s);
}

static void settle(struct driver *d, struct surface *s, uint64_t seq, int ok) {
    if (!s || !s->busy || s->seq != seq) return;
    s->busy = 0;
    s->failed = !ok;
    s->owner = NULL;
    pthread_cond_broadcast(&d->done);
    surface_drop(s);
}

static void *reader(void *arg) {
    struct context *c = arg;
    struct driver *d = c->drv;
    struct wire_head head;
    struct wire_done done;
    while (read_all(c->sock, &head, sizeof head) && head.type == WIRE_DONE && head.size == sizeof done && read_all(c->sock, &done, sizeof done)) {
        pthread_mutex_lock(&d->lock);
        struct surface *found = NULL;
        struct table *t = &d->tables[SURFACES];
        for (int i = 0; i < t->count && !found; i++) {
            struct surface *s = t->at[i];
            if (s && s->busy && s->owner == c && s->seq == done.seq) found = s;
        }
        settle(d, found, done.seq, (int) done.ok);
        pthread_mutex_unlock(&d->lock);
    }
    pthread_mutex_lock(&d->lock);
    c->dead = 1;
    struct table *t = &d->tables[SURFACES];
    for (int i = 0; i < t->count; i++) {
        struct surface *s = t->at[i];
        if (s && s->busy && s->owner == c) settle(d, s, s->seq, 0);
    }
    pthread_mutex_unlock(&d->lock);
    return NULL;
}

static int allocate(size_t size) {
    static const char *const heaps[] = {"/dev/dma_heap/system", "/dev/dma_heap/qcom,system"};
    for (size_t i = 0; i < sizeof heaps / sizeof *heaps; i++) {
        int heap = open(heaps[i], O_RDONLY | O_CLOEXEC);
        if (heap < 0) continue;
        struct dma_heap_allocation_data ask = {.len = size, .fd_flags = O_RDWR | O_CLOEXEC};
        int r = ioctl(heap, DMA_HEAP_IOCTL_ALLOC, &ask);
        close(heap);
        if (r == 0) return (int) ask.fd;
    }
    if (!getenv("OMALAUNCHER_VIDEO_TEST")) return -1;
    int fd = memfd_create("surface", MFD_CLOEXEC);
    if (fd >= 0 && ftruncate(fd, (off_t) size) == 0) return fd;
    if (fd >= 0) close(fd);
    return -1;
}

static void cpu_access(int fd, uint64_t flags) {
    struct dma_buf_sync sync = {.flags = flags};
    while (ioctl(fd, DMA_BUF_IOCTL_SYNC, &sync) < 0 && errno == EINTR);
}

static struct surface *surface_new(int width, int height, int format) {
    struct surface *s = calloc(1, sizeof *s);
    if (!s) return NULL;
    *s = (struct surface) {.fd = -1, .width = width, .height = height, .format = format, .users = 1};
    s->stride = (uint32_t) ALIGNED(width * (format == FORMAT_P010 ? 2 : 1), 256);
    s->uv_offset = (uint32_t) ALIGNED((size_t) s->stride * (size_t) ALIGNED(height, 32), 4096);
    s->size = ALIGNED(s->uv_offset + (size_t) s->stride * (size_t) ALIGNED(height, 32) / 2, (size_t) 4096);
    s->fd = allocate(s->size);
    s->map = s->fd < 0 ? MAP_FAILED : mmap(NULL, s->size, PROT_READ | PROT_WRITE, MAP_SHARED, s->fd, 0);
    if (s->map == MAP_FAILED) {
        s->map = NULL;
        surface_drop(s);
        return NULL;
    }
    cpu_access(s->fd, DMA_BUF_SYNC_START | DMA_BUF_SYNC_WRITE);
    memset(s->map, 0, s->uv_offset);
    memset(s->map + s->uv_offset, 0x80, s->size - s->uv_offset);
    cpu_access(s->fd, DMA_BUF_SYNC_END | DMA_BUF_SYNC_WRITE);
    return s;
}

static VAStatus query_profiles(VADriverContextP ctx, VAProfile *list, int *count) {
    struct driver *d = driver_of(ctx);
    memcpy(list, d->profiles, sizeof(VAProfile) * (size_t) d->profile_count);
    *count = d->profile_count;
    return VA_STATUS_SUCCESS;
}

static int codec_of(struct driver *d, VAProfile profile) {
    for (size_t i = 0; i < sizeof supported / sizeof *supported; i++) if (supported[i].profile == profile && d->codecs & 1u << supported[i].codec) return supported[i].codec;
    return -1;
}

static int ten_bit(VAProfile profile) {
    for (size_t i = 0; i < sizeof supported / sizeof *supported; i++) if (supported[i].profile == profile) return supported[i].ten_bit;
    return 0;
}

static unsigned depths(VAProfile profile) {
    if (profile == VAProfileAV1Profile0) return VA_RT_FORMAT_YUV420 | VA_RT_FORMAT_YUV420_10;
    return ten_bit(profile) ? VA_RT_FORMAT_YUV420_10 : VA_RT_FORMAT_YUV420;
}

static VAStatus query_entrypoints(VADriverContextP ctx, VAProfile profile, VAEntrypoint *list, int *count) {
    if (codec_of(driver_of(ctx), profile) < 0) return VA_STATUS_ERROR_UNSUPPORTED_PROFILE;
    list[0] = VAEntrypointVLD;
    *count = 1;
    return VA_STATUS_SUCCESS;
}

static VAStatus get_attributes(VADriverContextP ctx, VAProfile profile, VAEntrypoint entry, VAConfigAttrib *list, int count) {
    if (codec_of(driver_of(ctx), profile) < 0) return VA_STATUS_ERROR_UNSUPPORTED_PROFILE;
    if (entry != VAEntrypointVLD) return VA_STATUS_ERROR_UNSUPPORTED_ENTRYPOINT;
    for (int i = 0; i < count; i++) {
        switch (list[i].type) {
            case VAConfigAttribRTFormat: list[i].value = depths(profile); break;
            case VAConfigAttribDecSliceMode: list[i].value = VA_DEC_SLICE_MODE_NORMAL; break;
            case VAConfigAttribMaxPictureWidth: case VAConfigAttribMaxPictureHeight: list[i].value = 8192; break;
            default: list[i].value = VA_ATTRIB_NOT_SUPPORTED;
        }
    }
    return VA_STATUS_SUCCESS;
}

static VAStatus create_config(VADriverContextP ctx, VAProfile profile, VAEntrypoint entry, VAConfigAttrib *list, int count, VAConfigID *id) {
    struct driver *d = driver_of(ctx);
    int codec = codec_of(d, profile);
    if (codec < 0) return VA_STATUS_ERROR_UNSUPPORTED_PROFILE;
    if (entry != VAEntrypointVLD) return VA_STATUS_ERROR_UNSUPPORTED_ENTRYPOINT;
    struct config *c = malloc(sizeof *c);
    if (!c) return VA_STATUS_ERROR_ALLOCATION_FAILED;
    *c = (struct config) {profile, codec};
    pthread_mutex_lock(&d->lock);
    *id = add(d, CONFIGS, c);
    pthread_mutex_unlock(&d->lock);
    return VA_STATUS_SUCCESS;
}

static VAStatus destroy_config(VADriverContextP ctx, VAConfigID id) {
    struct driver *d = driver_of(ctx);
    pthread_mutex_lock(&d->lock);
    struct config *c = take(d, CONFIGS, id);
    pthread_mutex_unlock(&d->lock);
    free(c);
    return c ? VA_STATUS_SUCCESS : VA_STATUS_ERROR_INVALID_CONFIG;
}

static VAStatus query_config(VADriverContextP ctx, VAConfigID id, VAProfile *profile, VAEntrypoint *entry, VAConfigAttrib *list, int *count) {
    struct driver *d = driver_of(ctx);
    pthread_mutex_lock(&d->lock);
    struct config *c = find(d, CONFIGS, id);
    if (c) *profile = c->profile;
    pthread_mutex_unlock(&d->lock);
    if (!c) return VA_STATUS_ERROR_INVALID_CONFIG;
    *entry = VAEntrypointVLD;
    list[0] = (VAConfigAttrib) {VAConfigAttribRTFormat, depths(*profile)};
    *count = 1;
    return VA_STATUS_SUCCESS;
}

static VAStatus surface_attributes(VADriverContextP ctx, VAConfigID id, VASurfaceAttrib *list, unsigned *count) {
    struct driver *d = driver_of(ctx);
    pthread_mutex_lock(&d->lock);
    struct config *c = find(d, CONFIGS, id);
    int deep = c && ten_bit(c->profile), both = c && c->profile == VAProfileAV1Profile0;
    pthread_mutex_unlock(&d->lock);
    if (!c) return VA_STATUS_ERROR_INVALID_CONFIG;
    const struct { VASurfaceAttribType type; uint32_t flags; int value; } all[] = {
        {VASurfaceAttribPixelFormat, VA_SURFACE_ATTRIB_GETTABLE | VA_SURFACE_ATTRIB_SETTABLE, (int) (deep ? VA_FOURCC_P010 : VA_FOURCC_NV12)},
        {VASurfaceAttribPixelFormat, VA_SURFACE_ATTRIB_GETTABLE | VA_SURFACE_ATTRIB_SETTABLE, (int) VA_FOURCC_P010},
        {VASurfaceAttribMinWidth, VA_SURFACE_ATTRIB_GETTABLE, 96},
        {VASurfaceAttribMinHeight, VA_SURFACE_ATTRIB_GETTABLE, 96},
        {VASurfaceAttribMaxWidth, VA_SURFACE_ATTRIB_GETTABLE, 8192},
        {VASurfaceAttribMaxHeight, VA_SURFACE_ATTRIB_GETTABLE, 8192},
        {VASurfaceAttribMemoryType, VA_SURFACE_ATTRIB_GETTABLE | VA_SURFACE_ATTRIB_SETTABLE, VA_SURFACE_ATTRIB_MEM_TYPE_VA | VA_SURFACE_ATTRIB_MEM_TYPE_DRM_PRIME_2},
    };
    unsigned n = sizeof all / sizeof *all - !both, room = *count;
    *count = n;
    if (!list) return VA_STATUS_SUCCESS;
    if (room < n) return VA_STATUS_ERROR_MAX_NUM_EXCEEDED;
    for (unsigned i = 0, from = 0; i < n; i++, from++) {
        if (from == 1 && !both) from++;
        list[i] = (VASurfaceAttrib) {.type = all[from].type, .flags = all[from].flags, .value = {.type = VAGenericValueTypeInteger, .value.i = all[from].value}};
    }
    return VA_STATUS_SUCCESS;
}

static VAStatus destroy_surfaces(VADriverContextP ctx, VASurfaceID *list, int count);

static VAStatus create_surfaces(VADriverContextP ctx, unsigned format, unsigned width, unsigned height, VASurfaceID *list, unsigned count, VASurfaceAttrib *attribs, unsigned attrib_count) {
    struct driver *d = driver_of(ctx);
    int kind = format & VA_RT_FORMAT_YUV420_10 ? FORMAT_P010 : FORMAT_NV12;
    if (!(format & (VA_RT_FORMAT_YUV420 | VA_RT_FORMAT_YUV420_10))) return VA_STATUS_ERROR_UNSUPPORTED_RT_FORMAT;
    for (unsigned i = 0; i < attrib_count; i++) {
        int value = attribs[i].value.value.i;
        if (attribs[i].type == VASurfaceAttribMemoryType && !(value & VA_SURFACE_ATTRIB_MEM_TYPE_VA)) return VA_STATUS_ERROR_UNSUPPORTED_MEMORY_TYPE;
        if (attribs[i].type != VASurfaceAttribPixelFormat || !(attribs[i].flags & VA_SURFACE_ATTRIB_SETTABLE)) continue;
        if (value == (int) VA_FOURCC_P010) kind = FORMAT_P010;
        else if (value == (int) VA_FOURCC_NV12) kind = FORMAT_NV12;
        else return VA_STATUS_ERROR_ATTR_NOT_SUPPORTED;
    }
    for (unsigned i = 0; i < count; i++) {
        struct surface *s = surface_new((int) width, (int) height, kind);
        if (!s) {
            say(d, "no memory for a %ux%u surface", width, height);
            destroy_surfaces(ctx, list, (int) i);
            return VA_STATUS_ERROR_ALLOCATION_FAILED;
        }
        pthread_mutex_lock(&d->lock);
        list[i] = s->id = add(d, SURFACES, s);
        pthread_mutex_unlock(&d->lock);
    }
    say(d, "%u surfaces %ux%u %s", count, width, height, kind ? "P010" : "NV12");
    return VA_STATUS_SUCCESS;
}

static VAStatus create_surfaces_old(VADriverContextP ctx, int width, int height, int format, int count, VASurfaceID *list) {
    return create_surfaces(ctx, (unsigned) format, (unsigned) width, (unsigned) height, list, (unsigned) count, NULL, 0);
}

static void forget(struct driver *d, VASurfaceID id) {
    struct table *t = &d->tables[CONTEXTS];
    for (int i = 0; i < t->count; i++) {
        struct context *c = t->at[i];
        for (int k = 0; c && k < c->told_count; k++) if (c->told[k] == id) {
            c->told[k] = c->told[--c->told_count];
            uint32_t gone = id;
            pthread_mutex_lock(&c->sending);
            tell(c->sock, WIRE_FORGET, &gone, sizeof gone, NULL, 0, -1);
            pthread_mutex_unlock(&c->sending);
        }
    }
}

static VAStatus destroy_surfaces(VADriverContextP ctx, VASurfaceID *list, int count) {
    struct driver *d = driver_of(ctx);
    pthread_mutex_lock(&d->lock);
    for (int i = 0; i < count; i++) {
        struct surface *s = find(d, SURFACES, list[i]);
        if (!s) continue;
        if (s->busy) settle(d, s, s->seq, 0);
        take(d, SURFACES, list[i]);
        forget(d, list[i]);
        s->gone = 1;
        surface_drop(s);
    }
    pthread_mutex_unlock(&d->lock);
    return VA_STATUS_SUCCESS;
}

static VAStatus create_context(VADriverContextP ctx, VAConfigID config, int width, int height, int flag, VASurfaceID *targets, int count, VAContextID *id) {
    struct driver *d = driver_of(ctx);
    pthread_mutex_lock(&d->lock);
    struct config *have = find(d, CONFIGS, config);
    struct config copy = have ? *have : (struct config) {0};
    pthread_mutex_unlock(&d->lock);
    if (!have) return VA_STATUS_ERROR_INVALID_CONFIG;
    struct context *c = calloc(1, sizeof *c);
    if (!c) return VA_STATUS_ERROR_ALLOCATION_FAILED;
    *c = (struct context) {.config = copy, .width = width, .height = height, .drv = d};
    pthread_mutex_init(&c->sending, NULL);
    struct wire_open open = {WIRE_VERSION, (uint32_t) copy.codec, (uint32_t) width, (uint32_t) height, (uint32_t) ten_bit(copy.profile)};
    struct wire_opened answer;
    c->sock = dial(&open, &answer);
    if (c->sock < 0 || !answer.ok || pthread_create(&c->reader, NULL, reader, c) != 0) {
        say(d, "no decoder for profile %d %dx%d", copy.profile, width, height);
        if (c->sock >= 0) close(c->sock);
        pthread_mutex_destroy(&c->sending);
        free(c);
        return VA_STATUS_ERROR_RESOLUTION_NOT_SUPPORTED;
    }
    c->reorders = (int) answer.reorders;
    pthread_mutex_lock(&d->lock);
    *id = add(d, CONTEXTS, c);
    pthread_mutex_unlock(&d->lock);
    say(d, "decoder for profile %d %dx%d", copy.profile, width, height);
    return VA_STATUS_SUCCESS;
}

static void buffer_free(struct buffer *b) {
    if (!b) return;
    if (b->of) surface_drop(b->of);
    else free(b->data);
    free(b);
}

static VAStatus submit(struct driver *d, struct context *c, int silent);

static struct timespec deadline(uint64_t patience_ns) {
    struct timespec until;
    clock_gettime(CLOCK_MONOTONIC, &until);
    until.tv_sec += (time_t) (patience_ns / 1000000000);
    until.tv_nsec += (long) (patience_ns % 1000000000);
    if (until.tv_nsec >= 1000000000) {
        until.tv_nsec -= 1000000000;
        until.tv_sec++;
    }
    return until;
}

static void finish(struct driver *d, struct context *c) {
    submit(d, c, 0);
    struct timespec until = deadline((uint64_t) PICTURE_WAIT_S * 1000000000);
    struct table *t = &d->tables[SURFACES];
    for (int i = 0, r = 0; i < t->count && r != ETIMEDOUT; i++) {
        struct surface *s;
        while ((s = t->at[i]) && s->busy && s->owner == c && r != ETIMEDOUT) r = pthread_cond_timedwait(&d->done, &d->lock, &until);
    }
}

static VAStatus destroy_context(VADriverContextP ctx, VAContextID id) {
    struct driver *d = driver_of(ctx);
    pthread_mutex_lock(&d->lock);
    struct context *c = find(d, CONTEXTS, id);
    if (c) finish(d, c);
    take(d, CONTEXTS, id);
    pthread_mutex_unlock(&d->lock);
    if (!c) return VA_STATUS_ERROR_INVALID_CONTEXT;
    shutdown(c->sock, SHUT_RDWR);
    pthread_join(c->reader, NULL);
    close(c->sock);
    buffer_free(c->pic);
    buffer_free(c->matrix);
    for (int i = 0; i < c->slice_count; i++) free((void *) c->slices[i].param);
    free(c->slices);
    free(c->data);
    free(c->unit);
    free(c->scratch);
    free(c->told);
    av1_free(&c->av1);
    pthread_mutex_destroy(&c->sending);
    free(c);
    return VA_STATUS_SUCCESS;
}

static VAStatus create_buffer(VADriverContextP ctx, VAContextID context, VABufferType type, unsigned size, unsigned count, void *data, VABufferID *id) {
    struct driver *d = driver_of(ctx);
    struct buffer *b = calloc(1, sizeof *b);
    if (!b || !(b->data = calloc(count ? count : 1, size + 8))) {
        free(b);
        return VA_STATUS_ERROR_ALLOCATION_FAILED;
    }
    b->type = type;
    b->size = size;
    b->count = count;
    if (data) memcpy(b->data, data, (size_t) size * count);
    pthread_mutex_lock(&d->lock);
    *id = add(d, BUFFERS, b);
    pthread_mutex_unlock(&d->lock);
    return VA_STATUS_SUCCESS;
}

static struct buffer *buffer_of(VADriverContextP ctx, VABufferID id) {
    struct driver *d = driver_of(ctx);
    pthread_mutex_lock(&d->lock);
    struct buffer *b = find(d, BUFFERS, id);
    pthread_mutex_unlock(&d->lock);
    return b;
}

static VAStatus buffer_elements(VADriverContextP ctx, VABufferID id, unsigned count) {
    struct buffer *b = buffer_of(ctx, id);
    if (!b || count > b->count) return VA_STATUS_ERROR_INVALID_BUFFER;
    b->count = count;
    return VA_STATUS_SUCCESS;
}

static VAStatus map_buffer(VADriverContextP ctx, VABufferID id, void **data) {
    struct buffer *b = buffer_of(ctx, id);
    if (!b) return VA_STATUS_ERROR_INVALID_BUFFER;
    if (b->of) cpu_access(b->of->fd, DMA_BUF_SYNC_START | DMA_BUF_SYNC_RW);
    *data = b->data;
    return VA_STATUS_SUCCESS;
}

static VAStatus map_buffer2(VADriverContextP ctx, VABufferID id, void **data, uint32_t flags) {
    return map_buffer(ctx, id, data);
}

static VAStatus unmap_buffer(VADriverContextP ctx, VABufferID id) {
    struct buffer *b = buffer_of(ctx, id);
    if (!b) return VA_STATUS_ERROR_INVALID_BUFFER;
    if (b->of) cpu_access(b->of->fd, DMA_BUF_SYNC_END | DMA_BUF_SYNC_RW);
    return VA_STATUS_SUCCESS;
}

static VAStatus destroy_buffer(VADriverContextP ctx, VABufferID id) {
    struct driver *d = driver_of(ctx);
    pthread_mutex_lock(&d->lock);
    struct buffer *b = take(d, BUFFERS, id);
    buffer_free(b);
    pthread_mutex_unlock(&d->lock);
    return b ? VA_STATUS_SUCCESS : VA_STATUS_ERROR_INVALID_BUFFER;
}

static int grow(uint8_t **at, size_t *cap, size_t need) {
    if (*cap >= need) return 1;
    uint8_t *more = realloc(*at, need + need / 2);
    if (!more) return 0;
    *at = more;
    *cap = need + need / 2;
    return 1;
}

static int introduce(struct context *c, struct surface *s) {
    for (int i = 0; i < c->told_count; i++) if (c->told[i] == s->id) return 1;
    if (c->told_count == c->told_cap) {
        VASurfaceID *more = realloc(c->told, sizeof *more * (size_t) (c->told_cap + 32));
        if (!more) return 0;
        c->told = more;
        c->told_cap += 32;
    }
    struct wire_surface about = {s->id, (uint32_t) s->width, (uint32_t) s->height, (uint32_t) s->format, s->stride, s->uv_offset, (uint32_t) s->size};
    pthread_mutex_lock(&c->sending);
    int ok = tell(c->sock, WIRE_SURFACE, &about, sizeof about, NULL, 0, s->fd);
    pthread_mutex_unlock(&c->sending);
    if (ok) c->told[c->told_count++] = s->id;
    return ok;
}

static VAStatus submit(struct driver *d, struct context *c, int silent) {
    struct surface *s = c->half;
    c->half = NULL;
    if (!s || !c->unit_size) return VA_STATUS_SUCCESS;
    size_t size = c->unit_size;
    c->unit_size = 0;
    if (c->dead || s->gone || !introduce(c, s)) {
        surface_drop(s);
        return VA_STATUS_ERROR_DECODING_ERROR;
    }
    if (s->busy) settle(d, s, s->seq, 0);
    s->busy = 1;
    s->failed = 0;
    s->owner = c;
    s->seq = ++c->seq;
    struct wire_decode order = {s->seq, s->id, silent ? DECODE_SILENT : 0};
    pthread_mutex_lock(&c->sending);
    pthread_mutex_unlock(&d->lock);
    int ok = tell(c->sock, WIRE_DECODE, &order, sizeof order, c->unit, size, -1);
    pthread_mutex_unlock(&c->sending);
    pthread_mutex_lock(&d->lock);
    if (!ok) settle(d, s, order.seq, 0);
    return ok ? VA_STATUS_SUCCESS : VA_STATUS_ERROR_DECODING_ERROR;
}

static VAStatus begin_picture(VADriverContextP ctx, VAContextID id, VASurfaceID target) {
    struct driver *d = driver_of(ctx);
    pthread_mutex_lock(&d->lock);
    struct context *c = find(d, CONTEXTS, id);
    struct surface *s = find(d, SURFACES, target);
    VAStatus status = !c ? VA_STATUS_ERROR_INVALID_CONTEXT : !s ? VA_STATUS_ERROR_INVALID_SURFACE : c->dead ? VA_STATUS_ERROR_DECODING_ERROR : VA_STATUS_SUCCESS;
    if (status == VA_STATUS_SUCCESS) {
        if (c->half && c->half != s) submit(d, c, 0);
        c->target = s;
        c->data_size = 0;
        for (int i = 0; i < c->slice_count; i++) free((void *) c->slices[i].param);
        c->slice_count = 0;
    }
    pthread_mutex_unlock(&d->lock);
    return status;
}

static struct buffer *copy_of(const struct buffer *b) {
    struct buffer *copy = calloc(1, sizeof *copy);
    if (!copy) return NULL;
    *copy = *b;
    copy->data = malloc((size_t) b->size * b->count + 8);
    if (!copy->data) {
        free(copy);
        return NULL;
    }
    memcpy(copy->data, b->data, (size_t) b->size * b->count);
    return copy;
}

static int take_slices(struct context *c, const struct buffer *params) {
    for (unsigned i = 0; i < params->count; i++) {
        if (c->slice_count == c->slice_cap) {
            struct slice *more = realloc(c->slices, sizeof *more * (size_t) (c->slice_cap + 64));
            if (!more) return 0;
            c->slices = more;
            c->slice_cap += 64;
        }
        void *param = malloc(params->size);
        if (!param) return 0;
        memcpy(param, params->data + (size_t) i * params->size, params->size);
        c->slices[c->slice_count++] = (struct slice) {.param = param};
    }
    return 1;
}

static int take_data(struct context *c, const struct buffer *b) {
    size_t size = (size_t) b->size * b->count, base = c->data_size;
    if (!grow(&c->data, &c->data_cap, base + size + 64)) return 0;
    memcpy(c->data + base, b->data, size);
    c->data_size += size;
    for (int i = 0; i < c->slice_count; i++) {
        struct slice *s = &c->slices[i];
        if (s->size) continue;
        const VASliceParameterBufferBase *at = s->param;
        if (at->slice_data_offset > size || at->slice_data_size > size - at->slice_data_offset) return 0;
        s->data = (const uint8_t *) (base + at->slice_data_offset);
        s->size = at->slice_data_size;
    }
    return 1;
}

static VAStatus render_picture(VADriverContextP ctx, VAContextID id, VABufferID *list, int count) {
    struct driver *d = driver_of(ctx);
    pthread_mutex_lock(&d->lock);
    struct context *c = find(d, CONTEXTS, id);
    VAStatus status = c && c->target ? VA_STATUS_SUCCESS : VA_STATUS_ERROR_INVALID_CONTEXT;
    for (int i = 0; i < count && status == VA_STATUS_SUCCESS; i++) {
        struct buffer *b = find(d, BUFFERS, list[i]);
        if (!b) {
            status = VA_STATUS_ERROR_INVALID_BUFFER;
            break;
        }
        int ok = 1;
        if (b->type == VAPictureParameterBufferType) {
            buffer_free(c->pic);
            buffer_free(c->matrix);
            c->matrix = NULL;
            ok = (c->pic = copy_of(b)) != NULL;
        } else if (b->type == VAIQMatrixBufferType) {
            buffer_free(c->matrix);
            ok = (c->matrix = copy_of(b)) != NULL;
        } else if (b->type == VASliceParameterBufferType) {
            ok = take_slices(c, b);
        } else if (b->type == VASliceDataBufferType) {
            ok = take_data(c, b);
        }
        if (!ok) status = VA_STATUS_ERROR_INVALID_PARAMETER;
    }
    pthread_mutex_unlock(&d->lock);
    return status;
}

static int one_field(const struct context *c) {
    if (c->config.codec != CODEC_H264 || !c->pic) return 0;
    const VAPictureParameterBufferH264 *pp = (const void *) c->pic->data;
    return pp->pic_fields.bits.field_pic_flag;
}

static VAStatus wait_for(struct driver *d, struct surface *s, uint64_t patience_ns);

static struct surface *shown_on(struct driver *d, const struct context *c, struct surface *target) {
    const VADecPictureParameterBufferAV1 *pp = (const void *) c->pic->data;
    struct surface *shown = pp->film_grain_info.film_grain_info_fields.bits.apply_grain ? find(d, SURFACES, pp->current_display_picture) : NULL;
    return shown ? shown : target;
}

static VAStatus end_picture(VADriverContextP ctx, VAContextID id) {
    struct driver *d = driver_of(ctx);
    pthread_mutex_lock(&d->lock);
    struct context *c = find(d, CONTEXTS, id);
    if (!c || !c->target || !c->pic || !c->slice_count) {
        pthread_mutex_unlock(&d->lock);
        return c ? VA_STATUS_ERROR_INVALID_PARAMETER : VA_STATUS_ERROR_INVALID_CONTEXT;
    }
    struct surface *target = c->target;
    if (c->config.codec == CODEC_AV1) target = shown_on(d, c, target);
    c->target = NULL;
    size_t need = c->unit_size + c->data_size * 2 + c->av1.data_size + (size_t) c->slice_count * 1024 + 65536, scratch_cap = 0;
    struct slice *slices = malloc(sizeof *slices * (size_t) c->slice_count);
    uint8_t *scratch = malloc(scratch_cap = c->data_size * 2 + 65536);
    int silent = 0, made = 0;
    if (slices && scratch && grow(&c->unit, &c->unit_cap, need)) {
        for (int i = 0; i < c->slice_count; i++) slices[i] = (struct slice) {c->slices[i].param, c->data + (size_t) c->slices[i].data, c->slices[i].size};
        struct picture p = {
            .pic = c->pic->data, .matrix = c->matrix ? c->matrix->data : NULL, .slices = slices, .slice_count = c->slice_count,
            .width = c->width, .height = c->height, .second_field = c->half != NULL, .reorders = c->reorders, .profile = c->config.profile,
        };
        struct stream s = {.out = c->unit, .cap = c->unit_cap, .size = c->unit_size, .scratch = scratch, .known = c->known, .known_size = c->known_size};
        switch (c->config.codec) {
            case CODEC_H264: made = h264_unit(&s, &p); break;
            case CODEC_HEVC: made = hevc_unit(&s, &p); break;
            case CODEC_AV1: made = av1_unit(&s, &p, &c->av1); break;
            case CODEC_VP9: made = vp9_unit(&s, &p, &silent); break;
        }
        c->unit_size = made ? s.size : 0;
        c->known_size = s.known_size;
    }
    free(slices);
    free(scratch);
    VAStatus status = VA_STATUS_SUCCESS;
    if (!made) {
        say(d, "a picture this driver can't rebuild");
        if (c->half) surface_drop(c->half);
        c->half = NULL;
        status = VA_STATUS_ERROR_DECODING_ERROR;
    } else {
        int second = c->half != NULL;
        if (!second) {
            c->half = target;
            target->users++;
        }
        if (second || !one_field(c)) status = submit(d, c, silent);
        if (status == VA_STATUS_SUCCESS && ((target->exported && !d->waits) || d->always)) wait_for(d, target, (uint64_t) PICTURE_WAIT_S * 1000000000);
    }
    pthread_mutex_unlock(&d->lock);
    return status;
}

static VAStatus wait_for(struct driver *d, struct surface *s, uint64_t patience_ns) {
    struct table *t = &d->tables[CONTEXTS];
    for (int i = 0; i < t->count; i++) {
        struct context *c = t->at[i];
        if (c && c->half == s) submit(d, c, 0);
    }
    struct timespec until = deadline(patience_ns);
    s->users++;
    int r = 0;
    while (s->busy && r != ETIMEDOUT) r = pthread_cond_timedwait(&d->done, &d->lock, &until);
    VAStatus status = s->busy ? VA_STATUS_ERROR_TIMEDOUT : s->failed ? VA_STATUS_ERROR_DECODING_ERROR : VA_STATUS_SUCCESS;
    surface_drop(s);
    return status;
}

static VAStatus sync_surface2(VADriverContextP ctx, VASurfaceID id, uint64_t patience_ns) {
    struct driver *d = driver_of(ctx);
    pthread_mutex_lock(&d->lock);
    d->waits = 1;
    struct surface *s = find(d, SURFACES, id);
    uint64_t most = (uint64_t) PICTURE_WAIT_S * 1000000000;
    VAStatus status = s ? wait_for(d, s, patience_ns < most ? patience_ns : most) : VA_STATUS_ERROR_INVALID_SURFACE;
    pthread_mutex_unlock(&d->lock);
    if (status == VA_STATUS_ERROR_TIMEDOUT && patience_ns >= most) say(d, "surface %x got no picture", id);
    return status;
}

static VAStatus sync_surface(VADriverContextP ctx, VASurfaceID id) {
    VAStatus status = sync_surface2(ctx, id, VA_TIMEOUT_INFINITE);
    return status == VA_STATUS_ERROR_TIMEDOUT ? VA_STATUS_ERROR_DECODING_ERROR : status;
}

static VAStatus surface_status(VADriverContextP ctx, VASurfaceID id, VASurfaceStatus *status) {
    struct driver *d = driver_of(ctx);
    pthread_mutex_lock(&d->lock);
    struct surface *s = find(d, SURFACES, id);
    if (s) *status = s->busy ? VASurfaceRendering : VASurfaceReady;
    pthread_mutex_unlock(&d->lock);
    return s ? VA_STATUS_SUCCESS : VA_STATUS_ERROR_INVALID_SURFACE;
}

static VAStatus export_surface(VADriverContextP ctx, VASurfaceID id, uint32_t type, uint32_t flags, void *into) {
    if (type != VA_SURFACE_ATTRIB_MEM_TYPE_DRM_PRIME_2) return VA_STATUS_ERROR_UNSUPPORTED_MEMORY_TYPE;
    struct driver *d = driver_of(ctx);
    pthread_mutex_lock(&d->lock);
    struct surface *s = find(d, SURFACES, id);
    int fd = s ? fcntl(s->fd, F_DUPFD_CLOEXEC, 0) : -1;
    if (fd < 0) {
        pthread_mutex_unlock(&d->lock);
        return VA_STATUS_ERROR_INVALID_SURFACE;
    }
    s->exported = 1;
    int deep = s->format == FORMAT_P010;
    VADRMPRIMESurfaceDescriptor *out = into;
    *out = (VADRMPRIMESurfaceDescriptor) {.fourcc = deep ? VA_FOURCC_P010 : VA_FOURCC_NV12, .width = (uint32_t) s->width, .height = (uint32_t) s->height, .num_objects = 1};
    out->objects[0].fd = fd;
    out->objects[0].size = (uint32_t) s->size;
    if (flags & VA_EXPORT_SURFACE_COMPOSED_LAYERS) {
        out->num_layers = 1;
        out->layers[0].drm_format = out->fourcc;
        out->layers[0].num_planes = 2;
        out->layers[0].offset[1] = s->uv_offset;
        out->layers[0].pitch[0] = out->layers[0].pitch[1] = s->stride;
    } else {
        out->num_layers = 2;
        out->layers[0].drm_format = deep ? DRM_R16 : DRM_R8;
        out->layers[1].drm_format = deep ? DRM_GR1616 : DRM_GR88;
        out->layers[1].offset[0] = s->uv_offset;
        for (int i = 0; i < 2; i++) {
            out->layers[i].num_planes = 1;
            out->layers[i].pitch[0] = s->stride;
        }
    }
    pthread_mutex_unlock(&d->lock);
    return VA_STATUS_SUCCESS;
}

static const VAImageFormat formats[] = {
    {.fourcc = VA_FOURCC_NV12, .byte_order = VA_LSB_FIRST, .bits_per_pixel = 12},
    {.fourcc = VA_FOURCC_P010, .byte_order = VA_LSB_FIRST, .bits_per_pixel = 24},
};

static VAStatus image_formats(VADriverContextP ctx, VAImageFormat *list, int *count) {
    memcpy(list, formats, sizeof formats);
    *count = sizeof formats / sizeof *formats;
    return VA_STATUS_SUCCESS;
}

static VAStatus image_with(struct driver *d, int deep, int width, int height, uint32_t stride, uint32_t uv_offset, uint32_t size, struct buffer *b, VAImage *out) {
    struct image *i = calloc(1, sizeof *i);
    if (!i || !b) {
        free(i);
        return VA_STATUS_ERROR_ALLOCATION_FAILED;
    }
    i->va = (VAImage) {.format = formats[deep], .width = (uint16_t) width, .height = (uint16_t) height, .data_size = size, .num_planes = 2, .pitches = {stride, stride}, .offsets = {0, uv_offset}};
    i->va.buf = add(d, BUFFERS, b);
    i->va.image_id = add(d, IMAGES, i);
    *out = i->va;
    return VA_STATUS_SUCCESS;
}

static VAStatus create_image(VADriverContextP ctx, VAImageFormat *format, int width, int height, VAImage *out) {
    struct driver *d = driver_of(ctx);
    if (format->fourcc != VA_FOURCC_NV12 && format->fourcc != VA_FOURCC_P010) return VA_STATUS_ERROR_INVALID_IMAGE_FORMAT;
    int deep = format->fourcc == VA_FOURCC_P010;
    uint32_t stride = (uint32_t) ALIGNED(width * (deep ? 2 : 1), 64), uv = stride * (uint32_t) ALIGNED(height, 2), size = uv + uv / 2;
    struct buffer *b = calloc(1, sizeof *b);
    if (b) {
        *b = (struct buffer) {.type = VAImageBufferType, .size = size, .count = 1, .data = malloc(size)};
        if (!b->data) {
            free(b);
            b = NULL;
        }
    }
    pthread_mutex_lock(&d->lock);
    VAStatus status = image_with(d, deep, width, height, stride, uv, size, b, out);
    pthread_mutex_unlock(&d->lock);
    return status;
}

static VAStatus derive_image(VADriverContextP ctx, VASurfaceID id, VAImage *out) {
    struct driver *d = driver_of(ctx);
    pthread_mutex_lock(&d->lock);
    struct surface *s = find(d, SURFACES, id);
    struct buffer *b = s ? calloc(1, sizeof *b) : NULL;
    if (b) {
        *b = (struct buffer) {.type = VAImageBufferType, .size = (unsigned) s->size, .count = 1, .data = s->map, .of = s};
        s->users++;
    }
    VAStatus status = s ? image_with(d, s->format == FORMAT_P010, s->width, s->height, s->stride, s->uv_offset, (uint32_t) s->size, b, out) : VA_STATUS_ERROR_INVALID_SURFACE;
    pthread_mutex_unlock(&d->lock);
    return status;
}

static VAStatus destroy_image(VADriverContextP ctx, VAImageID id) {
    struct driver *d = driver_of(ctx);
    pthread_mutex_lock(&d->lock);
    struct image *i = take(d, IMAGES, id);
    if (i) buffer_free(take(d, BUFFERS, i->va.buf));
    pthread_mutex_unlock(&d->lock);
    free(i);
    return i ? VA_STATUS_SUCCESS : VA_STATUS_ERROR_INVALID_IMAGE;
}

static VAStatus copy_image(VADriverContextP ctx, VASurfaceID id, VAImageID image, int x, int y, unsigned width, unsigned height, int into_surface) {
    struct driver *d = driver_of(ctx);
    pthread_mutex_lock(&d->lock);
    struct surface *s = find(d, SURFACES, id);
    struct image *i = find(d, IMAGES, image);
    struct buffer *b = i ? find(d, BUFFERS, i->va.buf) : NULL;
    VAStatus status = !s ? VA_STATUS_ERROR_INVALID_SURFACE : !b ? VA_STATUS_ERROR_INVALID_IMAGE : wait_for(d, s, (uint64_t) PICTURE_WAIT_S * 1000000000);
    int bytes = s && s->format == FORMAT_P010 ? 2 : 1;
    if (status == VA_STATUS_SUCCESS && (bytes == 2) != (i->va.format.fourcc == VA_FOURCC_P010)) status = VA_STATUS_ERROR_INVALID_IMAGE_FORMAT;
    if (status == VA_STATUS_SUCCESS && (x < 0 || y < 0 || x + (int) width > s->width || y + (int) height > s->height || width > i->va.width || height > i->va.height)) status = VA_STATUS_ERROR_INVALID_PARAMETER;
    if (status == VA_STATUS_SUCCESS) {
        uint64_t how = into_surface ? DMA_BUF_SYNC_WRITE : DMA_BUF_SYNC_READ;
        cpu_access(s->fd, DMA_BUF_SYNC_START | how);
        for (int plane = 0; plane < 2; plane++) {
            size_t row = ((size_t) (plane ? ALIGNED(width, 2u) : width)) * (size_t) bytes;
            unsigned rows = plane ? (height + 1) / 2 : height;
            uint8_t *surface = s->map + (plane ? s->uv_offset : 0) + (size_t) s->stride * (size_t) (plane ? y / 2 : y) + (size_t) (plane ? x & ~1 : x) * (size_t) bytes;
            uint8_t *picture = b->data + i->va.offsets[plane];
            for (unsigned r = 0; r < rows; r++) {
                if (into_surface) memcpy(surface + (size_t) r * s->stride, picture + (size_t) r * i->va.pitches[plane], row);
                else memcpy(picture + (size_t) r * i->va.pitches[plane], surface + (size_t) r * s->stride, row);
            }
        }
        cpu_access(s->fd, DMA_BUF_SYNC_END | how);
    }
    pthread_mutex_unlock(&d->lock);
    return status;
}

static VAStatus get_image(VADriverContextP ctx, VASurfaceID id, int x, int y, unsigned width, unsigned height, VAImageID image) {
    return copy_image(ctx, id, image, x, y, width, height, 0);
}

static VAStatus put_image(VADriverContextP ctx, VASurfaceID id, VAImageID image, int sx, int sy, unsigned sw, unsigned sh, int dx, int dy, unsigned dw, unsigned dh) {
    if (sx || sy || sw != dw || sh != dh) return VA_STATUS_ERROR_UNIMPLEMENTED;
    return copy_image(ctx, id, image, dx, dy, dw, dh, 1);
}

static VAStatus no_subpictures(VADriverContextP ctx, VAImageFormat *list, unsigned *flags, unsigned *count) {
    *count = 0;
    return VA_STATUS_SUCCESS;
}

static VAStatus no_attributes(VADriverContextP ctx, VADisplayAttribute *list, int *count) {
    *count = 0;
    return VA_STATUS_SUCCESS;
}

static VAStatus absent(void) {
    return VA_STATUS_ERROR_UNIMPLEMENTED;
}

static VAStatus terminate(VADriverContextP ctx) {
    struct driver *d = driver_of(ctx);
    for (int i = 0; i < d->tables[CONTEXTS].count; i++) if (d->tables[CONTEXTS].at[i]) destroy_context(ctx, (unsigned) (CONTEXTS + 1) << 24 | (unsigned) i);
    for (int i = 0; i < d->tables[IMAGES].count; i++) if (d->tables[IMAGES].at[i]) destroy_image(ctx, (unsigned) (IMAGES + 1) << 24 | (unsigned) i);
    for (int i = 0; i < d->tables[BUFFERS].count; i++) buffer_free(d->tables[BUFFERS].at[i]);
    for (int i = 0; i < d->tables[SURFACES].count; i++) if (d->tables[SURFACES].at[i]) surface_drop(d->tables[SURFACES].at[i]);
    for (int i = 0; i < d->tables[CONFIGS].count; i++) free(d->tables[CONFIGS].at[i]);
    for (int k = 0; k < KINDS; k++) free(d->tables[k].at);
    pthread_mutex_destroy(&d->lock);
    pthread_cond_destroy(&d->done);
    free(d);
    ctx->pDriverData = NULL;
    return VA_STATUS_SUCCESS;
}

static VAStatus start(VADriverContextP ctx) {
    struct wire_open ask = {.version = WIRE_VERSION, .codec = CODECS};
    struct wire_opened answer;
    int sock = dial(&ask, &answer);
    if (sock < 0) return VA_STATUS_ERROR_UNKNOWN;
    close(sock);
    struct driver *d = calloc(1, sizeof *d);
    if (!d) return VA_STATUS_ERROR_ALLOCATION_FAILED;
    d->log = getenv("OMALAUNCHER_VIDEO_LOG") != NULL;
    d->always = getenv("OMALAUNCHER_VIDEO_WAIT") != NULL;
    d->codecs = answer.codecs;
    pthread_mutex_init(&d->lock, NULL);
    pthread_condattr_t clock;
    pthread_condattr_init(&clock);
    pthread_condattr_setclock(&clock, CLOCK_MONOTONIC);
    pthread_cond_init(&d->done, &clock);
    pthread_condattr_destroy(&clock);
    for (size_t i = 0; i < sizeof supported / sizeof *supported; i++) if (d->codecs & 1u << supported[i].codec) d->profiles[d->profile_count++] = supported[i].profile;
    ctx->pDriverData = d;
    ctx->version_major = VA_MAJOR_VERSION;
    ctx->version_minor = VA_MINOR_VERSION;
    ctx->max_profiles = MAX_PROFILES;
    ctx->max_entrypoints = 1;
    ctx->max_attributes = 8;
    ctx->max_image_formats = sizeof formats / sizeof *formats;
    ctx->max_subpic_formats = 1;
    ctx->max_display_attributes = 1;
    ctx->str_vendor = "Omalauncher: the phone's video decoder";
    void **slots = (void **) ctx->vtable;
    for (size_t i = 0; i < offsetof(struct VADriverVTable, reserved) / sizeof(void *); i++) slots[i] = (void *) absent;
    struct VADriverVTable *v = ctx->vtable;
    v->vaTerminate = terminate;
    v->vaQueryConfigProfiles = query_profiles;
    v->vaQueryConfigEntrypoints = query_entrypoints;
    v->vaGetConfigAttributes = get_attributes;
    v->vaCreateConfig = create_config;
    v->vaDestroyConfig = destroy_config;
    v->vaQueryConfigAttributes = query_config;
    v->vaCreateSurfaces = create_surfaces_old;
    v->vaDestroySurfaces = destroy_surfaces;
    v->vaCreateContext = create_context;
    v->vaDestroyContext = destroy_context;
    v->vaCreateBuffer = create_buffer;
    v->vaBufferSetNumElements = buffer_elements;
    v->vaMapBuffer = map_buffer;
    v->vaMapBuffer2 = map_buffer2;
    v->vaUnmapBuffer = unmap_buffer;
    v->vaDestroyBuffer = destroy_buffer;
    v->vaBeginPicture = begin_picture;
    v->vaRenderPicture = render_picture;
    v->vaEndPicture = end_picture;
    v->vaSyncSurface = sync_surface;
    v->vaSyncSurface2 = sync_surface2;
    v->vaQuerySurfaceStatus = surface_status;
    v->vaQueryImageFormats = image_formats;
    v->vaCreateImage = create_image;
    v->vaDeriveImage = derive_image;
    v->vaDestroyImage = destroy_image;
    v->vaGetImage = get_image;
    v->vaPutImage = put_image;
    v->vaQuerySubpictureFormats = no_subpictures;
    v->vaQueryDisplayAttributes = no_attributes;
    v->vaCreateSurfaces2 = create_surfaces;
    v->vaQuerySurfaceAttributes = surface_attributes;
    v->vaExportSurfaceHandle = export_surface;
    return VA_STATUS_SUCCESS;
}

#define ENTRY(major, minor) JOINED(major, minor)
#define JOINED(major, minor) __vaDriverInit_##major##_##minor
EXPORT VAStatus ENTRY(1, 0)(VADriverContextP ctx) {
    return start(ctx);
}
