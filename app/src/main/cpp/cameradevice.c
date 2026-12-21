#include <android/log.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/memfd.h>
#include <linux/videodev2.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <poll.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/un.h>
#include <time.h>
#include <unistd.h>
#include "cameradevice.h"
#include "device_wire.h"
#include "deviceio.h"

#define TAG "camera"
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define MAJOR_VIDEO 81
#define CAMERAS 2
#define CLIENTS 256
#define BUFFERS 8
#define SIZES 16
#define BUFFER_SPAN 0x10000u

enum { IDLE, QUEUED, OUT };

struct buffer {
    int fd, state;
    uint8_t *map;
    uint32_t size, used, sequence;
    struct timeval time;
};

struct shape {
    uint32_t fourcc, width, height, stride, size, fps;
};

struct client {
    int key, stream, camera, streaming, count;
    uint32_t sequence, priority;
    struct buffer buffers[BUFFERS];
};

struct camera {
    int door, minor, sizes;
    char name[32];
    uint32_t widths[SIZES], heights[SIZES];
    struct shape shape;
    struct client *owner, *holder;
};

static const uint32_t formats[] = {V4L2_PIX_FMT_NV12, V4L2_PIX_FMT_YUV420, V4L2_PIX_FMT_YUYV};
static const char *const format_names[] = {"Y/UV 4:2:0", "Planar YUV 4:2:0", "YUYV 4:2:2"};
static const uint32_t rates[] = {30, 15};
#define FORMATS ((int) (sizeof formats / sizeof formats[0]))
#define RATES ((int) (sizeof rates / sizeof rates[0]))

static struct camera cameras[CAMERAS];
static int camera_count;
static struct client *clients[CLIENTS];
static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static struct camera_hooks hooks;
static pthread_t listener;
static int listening;

void camera_set_hooks(struct camera_hooks h) { hooks = h; }

static int known_format(uint32_t fourcc) {
    for (int i = 0; i < FORMATS; i++) if (formats[i] == fourcc) return 1;
    return 0;
}

static void shape(struct shape *c, uint32_t fourcc, uint32_t width, uint32_t height) {
    c->fourcc = fourcc;
    c->width = width;
    c->height = height;
    c->stride = fourcc == V4L2_PIX_FMT_YUYV ? width * 2 : width;
    c->size = fourcc == V4L2_PIX_FMT_YUYV ? width * 2 * height : width * height * 3 / 2;
}

static struct shape *shape_of(const struct client *c) { return &cameras[c->camera].shape; }

static uint32_t top_priority(int camera) {
    uint32_t top = V4L2_PRIORITY_UNSET;
    for (int i = 0; i < CLIENTS; i++) if (clients[i] && clients[i]->camera == camera && clients[i]->priority > top) top = clients[i]->priority;
    return top;
}

static int outranked(const struct client *c) { return top_priority(c->camera) > c->priority; }

static int nearest_size(const struct camera *cam, uint32_t width, uint32_t height) {
    int best = 0;
    long best_cost = -1;
    for (int i = 0; i < cam->sizes; i++) {
        long dw = (long) cam->widths[i] - width, dh = (long) cam->heights[i] - height, cost = dw * dw + dh * dh;
        if (best_cost < 0 || cost < best_cost) best = i, best_cost = cost;
    }
    return best;
}

static void describe(const struct shape *c, struct v4l2_format *f) {
    memset(&f->fmt, 0, sizeof f->fmt);
    struct v4l2_pix_format *p = &f->fmt.pix;
    p->width = c->width;
    p->height = c->height;
    p->pixelformat = c->fourcc;
    p->field = V4L2_FIELD_NONE;
    p->bytesperline = c->stride;
    p->sizeimage = c->size;
    p->colorspace = V4L2_COLORSPACE_SRGB;
    p->ycbcr_enc = V4L2_YCBCR_ENC_601;
    p->quantization = V4L2_QUANTIZATION_FULL_RANGE;
    p->xfer_func = V4L2_XFER_FUNC_SRGB;
    p->priv = V4L2_PIX_FMT_PRIV_MAGIC;
}

static int try_format(const struct client *c, struct v4l2_format *f, struct shape *into) {
    if (f->type != V4L2_BUF_TYPE_VIDEO_CAPTURE) return -EINVAL;
    const struct camera *cam = &cameras[c->camera];
    int i = nearest_size(cam, f->fmt.pix.width, f->fmt.pix.height);
    struct shape shaped = cam->shape;
    shape(&shaped, known_format(f->fmt.pix.pixelformat) ? f->fmt.pix.pixelformat : formats[0], cam->widths[i], cam->heights[i]);
    describe(&shaped, f);
    if (into) *into = shaped;
    return 0;
}

static void free_buffers(struct client *c) {
    if (cameras[c->camera].holder == c) cameras[c->camera].holder = NULL;
    for (int i = 0; i < c->count; i++) {
        struct buffer *b = &c->buffers[i];
        if (b->map) munmap(b->map, b->size);
        if (b->fd >= 0) close(b->fd);
    }
    memset(c->buffers, 0, sizeof c->buffers);
    c->count = 0;
}

static int request(struct client *c, struct v4l2_requestbuffers *r) {
    if (r->type != V4L2_BUF_TYPE_VIDEO_CAPTURE) return -EINVAL;
    if (r->memory != V4L2_MEMORY_MMAP) return -EINVAL;
    if (c->streaming) return -EBUSY;
    struct camera *cam = &cameras[c->camera];
    if (cam->holder && cam->holder != c) return -EBUSY;
    if (outranked(c)) return -EBUSY;
    free_buffers(c);
    r->capabilities = V4L2_BUF_CAP_SUPPORTS_MMAP;
    r->flags = 0;
    memset(r->reserved, 0, sizeof r->reserved);
    if (r->count == 0) return 0;
    uint32_t want = r->count < 2 ? 2 : r->count > BUFFERS ? BUFFERS : r->count;
    for (uint32_t i = 0; i < want; i++) {
        struct buffer *b = &c->buffers[i];
        b->fd = (int) syscall(__NR_memfd_create, "camera", MFD_CLOEXEC);
        b->size = (shape_of(c)->size + 4095) & ~4095u;
        if (b->fd < 0 || ftruncate(b->fd, b->size) != 0) {
            if (b->fd >= 0) close(b->fd);
            b->fd = -1;
            break;
        }
        b->map = mmap(NULL, b->size, PROT_READ | PROT_WRITE, MAP_SHARED, b->fd, 0);
        if (b->map == MAP_FAILED) {
            b->map = NULL;
            close(b->fd);
            b->fd = -1;
            break;
        }
        c->count++;
    }
    if (c->count == 0) return -ENOMEM;
    cam->holder = c;
    r->count = (uint32_t) c->count;
    return 0;
}

static void tell(const struct client *c, int index, struct v4l2_buffer *b) {
    const struct buffer *m = &c->buffers[index];
    memset(b, 0, sizeof *b);
    b->index = (uint32_t) index;
    b->type = V4L2_BUF_TYPE_VIDEO_CAPTURE;
    b->memory = V4L2_MEMORY_MMAP;
    b->m.offset = DEVICE_MAP_FROM + (uint32_t) index * BUFFER_SPAN;
    b->length = shape_of(c)->size;
    b->bytesused = m->state == OUT ? m->used : 0;
    b->field = V4L2_FIELD_NONE;
    b->sequence = m->sequence;
    b->timestamp = m->time;
    b->flags = V4L2_BUF_FLAG_MAPPED | V4L2_BUF_FLAG_TIMESTAMP_MONOTONIC | V4L2_BUF_FLAG_TSTAMP_SRC_SOE | (m->state == QUEUED ? V4L2_BUF_FLAG_QUEUED : 0);
}

static int queue(struct client *c, struct v4l2_buffer *b) {
    if (b->type != V4L2_BUF_TYPE_VIDEO_CAPTURE || b->memory != V4L2_MEMORY_MMAP) return -EINVAL;
    if (b->index >= (uint32_t) c->count) return -EINVAL;
    struct buffer *m = &c->buffers[b->index];
    if (m->state == QUEUED) return -EINVAL;
    m->state = QUEUED;
    tell(c, (int) b->index, b);
    return 0;
}

static void start(struct client *c, int *call) {
    struct camera *cam = &cameras[c->camera];
    cam->owner = c;
    c->streaming = 1;
    c->sequence = 0;
    *call = 1;
}

static void stop(struct client *c, int *call) {
    struct camera *cam = &cameras[c->camera];
    if (cam->owner == c) {
        cam->owner = NULL;
        *call = -1;
    }
    c->streaming = 0;
    for (int i = 0; i < c->count; i++) c->buffers[i].state = IDLE;
}

static int frame_sizes(const struct client *c, struct v4l2_frmsizeenum *s) {
    const struct camera *cam = &cameras[c->camera];
    if (!known_format(s->pixel_format) || s->index >= (uint32_t) cam->sizes) return -EINVAL;
    s->type = V4L2_FRMSIZE_TYPE_DISCRETE;
    s->discrete.width = cam->widths[s->index];
    s->discrete.height = cam->heights[s->index];
    memset(s->reserved, 0, sizeof s->reserved);
    return 0;
}

static int frame_rates(const struct client *c, struct v4l2_frmivalenum *r) {
    const struct camera *cam = &cameras[c->camera];
    int sized = 0;
    for (int i = 0; i < cam->sizes; i++) if (cam->widths[i] == r->width && cam->heights[i] == r->height) sized = 1;
    if (!known_format(r->pixel_format) || !sized || r->index >= (uint32_t) RATES) return -EINVAL;
    r->type = V4L2_FRMIVAL_TYPE_DISCRETE;
    r->discrete.numerator = 1;
    r->discrete.denominator = rates[r->index];
    memset(r->reserved, 0, sizeof r->reserved);
    return 0;
}

static int parameters(struct client *c, struct v4l2_streamparm *p, int set) {
    if (p->type != V4L2_BUF_TYPE_VIDEO_CAPTURE) return -EINVAL;
    struct v4l2_captureparm *cap = &p->parm.capture;
    if (set && cap->timeperframe.numerator && cap->timeperframe.denominator) {
        uint32_t wanted = cap->timeperframe.denominator / cap->timeperframe.numerator, best = rates[0];
        for (int i = 0; i < RATES; i++) if ((rates[i] > wanted ? rates[i] - wanted : wanted - rates[i]) < (best > wanted ? best - wanted : wanted - best)) best = rates[i];
        shape_of(c)->fps = best;
    }
    memset(cap, 0, sizeof *cap);
    cap->capability = V4L2_CAP_TIMEPERFRAME;
    cap->timeperframe.numerator = 1;
    cap->timeperframe.denominator = shape_of(c)->fps;
    return 0;
}

static int handle(struct client *c, uint32_t command, uint8_t *body, int *call) {
    switch (command) {
    case VIDIOC_QUERYCAP: {
        struct v4l2_capability *cap = (void *) body;
        memset(cap, 0, sizeof *cap);
        strcpy((char *) cap->driver, "omalauncher");
        strncpy((char *) cap->card, cameras[c->camera].name, sizeof cap->card - 1);
        snprintf((char *) cap->bus_info, sizeof cap->bus_info, "platform:omalauncher-camera-%d", c->camera);
        cap->version = 0x060c00;
        cap->device_caps = V4L2_CAP_VIDEO_CAPTURE | V4L2_CAP_STREAMING | V4L2_CAP_EXT_PIX_FORMAT;
        cap->capabilities = cap->device_caps | V4L2_CAP_DEVICE_CAPS;
        return 0;
    }
    case VIDIOC_ENUM_FMT: {
        struct v4l2_fmtdesc *f = (void *) body;
        if (f->type != V4L2_BUF_TYPE_VIDEO_CAPTURE || f->index >= (uint32_t) FORMATS) return -EINVAL;
        uint32_t index = f->index, type = f->type;
        memset(f, 0, sizeof *f);
        f->index = index;
        f->type = type;
        f->pixelformat = formats[index];
        strncpy((char *) f->description, format_names[index], sizeof f->description - 1);
        return 0;
    }
    case VIDIOC_ENUM_FRAMESIZES: return frame_sizes(c, (void *) body);
    case VIDIOC_ENUM_FRAMEINTERVALS: return frame_rates(c, (void *) body);
    case VIDIOC_G_FMT: {
        struct v4l2_format *f = (void *) body;
        if (f->type != V4L2_BUF_TYPE_VIDEO_CAPTURE) return -EINVAL;
        describe(shape_of(c), f);
        return 0;
    }
    case VIDIOC_TRY_FMT: return try_format(c, (void *) body, NULL);
    case VIDIOC_S_FMT:
        if (cameras[c->camera].holder || outranked(c)) return -EBUSY;
        return try_format(c, (void *) body, shape_of(c));
    case VIDIOC_G_PARM: return parameters(c, (void *) body, 0);
    case VIDIOC_S_PARM: return parameters(c, (void *) body, 1);
    case VIDIOC_ENUMINPUT: {
        struct v4l2_input *in = (void *) body;
        if (in->index != 0) return -EINVAL;
        memset(in, 0, sizeof *in);
        strcpy((char *) in->name, "Camera");
        in->type = V4L2_INPUT_TYPE_CAMERA;
        return 0;
    }
    case VIDIOC_G_INPUT: *(int *) body = 0; return 0;
    case VIDIOC_S_INPUT: return *(int *) body == 0 ? 0 : -EINVAL;
    case VIDIOC_G_PRIORITY: *(uint32_t *) body = top_priority(c->camera); return 0;
    case VIDIOC_S_PRIORITY: {
        uint32_t wanted = *(uint32_t *) body;
        if (wanted == V4L2_PRIORITY_UNSET) wanted = V4L2_PRIORITY_DEFAULT;
        if (wanted > V4L2_PRIORITY_RECORD) return -EINVAL;
        if (outranked(c)) return -EBUSY;
        for (int i = 0; i < CLIENTS; i++) if (clients[i] && clients[i] != c && clients[i]->camera == c->camera && clients[i]->priority == V4L2_PRIORITY_RECORD && wanted == V4L2_PRIORITY_RECORD) return -EBUSY;
        c->priority = wanted;
        return 0;
    }
    case VIDIOC_REQBUFS: return request(c, (void *) body);
    case VIDIOC_QUERYBUF: {
        struct v4l2_buffer *b = (void *) body;
        if (b->type != V4L2_BUF_TYPE_VIDEO_CAPTURE || b->index >= (uint32_t) c->count) return -EINVAL;
        tell(c, (int) b->index, b);
        return 0;
    }
    case VIDIOC_QBUF: return queue(c, (void *) body);
    case VIDIOC_DQBUF: return c->streaming ? -EAGAIN : -EINVAL;
    case VIDIOC_STREAMON:
        if (*(uint32_t *) body != V4L2_BUF_TYPE_VIDEO_CAPTURE) return -EINVAL;
        if (c->count == 0) return -EINVAL;
        if (c->streaming) return 0;
        if (outranked(c)) return -EBUSY;
        if (cameras[c->camera].owner) return -EBUSY;
        start(c, call);
        return 0;
    case VIDIOC_STREAMOFF:
        if (*(uint32_t *) body != V4L2_BUF_TYPE_VIDEO_CAPTURE) return -EINVAL;
        stop(c, call);
        return 0;
    case VIDIOC_LOG_STATUS: return 0;
    default: return -ENOTTY;
    }
}

static struct client *client_by(uint32_t key) {
    for (int i = 0; i < CLIENTS; i++) if (clients[i] && clients[i]->key == (int) key) return clients[i];
    return NULL;
}

static int open_client(int camera, int *give) {
    int slot = -1, ends[2], one = 1;
    for (int i = 0; i < CLIENTS && slot < 0; i++) if (!clients[i]) slot = i;
    if (slot < 0) return -EBUSY;
    int key = device_pair(ends);
    if (key < 0) return -EIO;
    setsockopt(ends[1], IPPROTO_TCP, TCP_NODELAY, &one, sizeof one);
    device_mark(ends[0], MAJOR_VIDEO, cameras[camera].minor);
    struct client *c = calloc(1, sizeof *c);
    if (!c) {
        close(ends[0]);
        close(ends[1]);
        return -ENOMEM;
    }
    c->key = key;
    c->stream = ends[1];
    c->camera = camera;
    c->priority = V4L2_PRIORITY_DEFAULT;
    clients[slot] = c;
    *give = ends[0];
    return 0;
}

static void announce(int camera, int call, const struct shape *c) {
    if (call > 0 && hooks.started) hooks.started(camera, (int) c->width, (int) c->height, (int) c->fps);
    if (call < 0 && hooks.stopped) hooks.stopped(camera);
}

static void answer(int camera, int sock) {
    struct device_ask ask;
    uint8_t body[DEVICE_ROOM];
    struct iovec parts[2] = {{&ask, sizeof ask}, {body, sizeof body}};
    char control[CMSG_SPACE(sizeof(int) * DEVICE_PLANES)];
    struct msghdr m = {.msg_iov = parts, .msg_iovlen = 2, .msg_control = control, .msg_controllen = sizeof control};
    ssize_t n = recvmsg(sock, &m, MSG_CMSG_CLOEXEC);
    for (struct cmsghdr *h = n > 0 ? CMSG_FIRSTHDR(&m) : NULL; h; h = CMSG_NXTHDR(&m, h)) {
        if (h->cmsg_type != SCM_RIGHTS) continue;
        int count = (int) ((h->cmsg_len - CMSG_LEN(0)) / sizeof(int)), fds[DEVICE_PLANES];
        memcpy(fds, CMSG_DATA(h), sizeof(int) * (size_t) (count < DEVICE_PLANES ? count : DEVICE_PLANES));
        for (int i = 0; i < count && i < DEVICE_PLANES; i++) close(fds[i]);
    }
    if (n < (ssize_t) sizeof ask || (size_t) n != sizeof ask + ask.size) return;
    int give = -1, r = -ENODEV, call = 0;
    uint32_t size = 0;
    struct client *c = NULL;
    pthread_mutex_lock(&lock);
    if (ask.op == DEVICE_OPEN) {
        r = open_client(camera, &give);
    } else if ((c = client_by(ask.key))) {
        if (ask.op == DEVICE_IOCTL && _IOC_SIZE(ask.command) <= ask.size) {
            size = ask.size;
            r = handle(c, ask.command, body, &call);
        } else if (ask.op == DEVICE_MMAP) {
            uint32_t at = (uint32_t) ask.offset - DEVICE_MAP_FROM, index = at / BUFFER_SPAN;
            r = -EINVAL;
            if (at % BUFFER_SPAN == 0 && index < (uint32_t) c->count && c->buffers[index].fd >= 0) {
                give = fcntl(c->buffers[index].fd, F_DUPFD_CLOEXEC, 0);
                r = give < 0 ? -errno : 0;
            }
        }
    }
    struct shape shown = cameras[camera].shape;
    pthread_mutex_unlock(&lock);
    device_reply(sock, r, body, size, give);
    if (give >= 0) close(give);
    announce(camera, call, &shown);
}

static void finish(struct client *c) {
    int call = 0;
    stop(c, &call);
    free_buffers(c);
    close(c->stream);
    int camera = c->camera;
    free(c);
    pthread_mutex_unlock(&lock);
    announce(camera, call, NULL);
    pthread_mutex_lock(&lock);
}

static void *listen_all(void *unused) {
    (void) unused;
    for (;;) {
        struct pollfd all[CAMERAS + CLIENTS];
        struct client *of[CAMERAS + CLIENTS] = {0};
        int n = 0;
        pthread_mutex_lock(&lock);
        for (int i = 0; i < camera_count; i++) all[n++] = (struct pollfd) {.fd = cameras[i].door, .events = POLLIN};
        for (int i = 0; i < CLIENTS; i++) if (clients[i]) {
            all[n] = (struct pollfd) {.fd = clients[i]->stream, .events = POLLRDHUP};
            of[n++] = clients[i];
        }
        pthread_mutex_unlock(&lock);
        if (poll(all, (nfds_t) n, -1) < 0 && errno != EINTR) return NULL;
        for (int i = 0; i < n; i++) {
            if (!all[i].revents) continue;
            if (!of[i]) {
                int sock = accept4(all[i].fd, NULL, NULL, SOCK_CLOEXEC);
                if (sock < 0) continue;
                answer(i, sock);
                close(sock);
                continue;
            }
            if (!(all[i].revents & (POLLRDHUP | POLLHUP | POLLERR))) continue;
            pthread_mutex_lock(&lock);
            for (int k = 0; k < CLIENTS; k++) if (clients[k] == of[i]) {
                clients[k] = NULL;
                finish(of[i]);
            }
            pthread_mutex_unlock(&lock);
        }
    }
}

int camera_listen(const char *path, int minor, const char *name, const int *sizes, int size_count) {
    struct sockaddr_un at = {.sun_family = AF_UNIX};
    if (strlen(path) >= sizeof at.sun_path || size_count <= 0) return 0;
    pthread_mutex_lock(&lock);
    if (camera_count == CAMERAS) {
        pthread_mutex_unlock(&lock);
        return 0;
    }
    struct camera *cam = &cameras[camera_count];
    strcpy(at.sun_path, path);
    unlink(path);
    int door = socket(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, 0);
    struct timespec number[2] = {{.tv_sec = MAJOR_VIDEO << 16 | minor}, {.tv_sec = MAJOR_VIDEO << 16 | minor}};
    if (door < 0 || bind(door, (struct sockaddr *) &at, sizeof at) != 0 || chmod(path, 01700) != 0 || utimensat(AT_FDCWD, path, number, 0) != 0 || listen(door, 32) != 0) {
        LOGW("no camera %s: %s", name, strerror(errno));
        if (door >= 0) close(door);
        pthread_mutex_unlock(&lock);
        return 0;
    }
    cam->door = door;
    cam->minor = minor;
    strncpy(cam->name, name, sizeof cam->name - 1);
    for (int i = 0; i < size_count && cam->sizes < SIZES; i++) {
        cam->widths[cam->sizes] = (uint32_t) sizes[2 * i] & ~1u;
        cam->heights[cam->sizes] = (uint32_t) sizes[2 * i + 1] & ~1u;
        cam->sizes++;
    }
    int usual = nearest_size(cam, 1280, 720);
    shape(&cam->shape, formats[0], cam->widths[usual], cam->heights[usual]);
    cam->shape.fps = rates[0];
    camera_count++;
    int fresh = !listening;
    listening = 1;
    pthread_mutex_unlock(&lock);
    if (fresh) {
        if (pthread_create(&listener, NULL, listen_all, NULL) != 0) return 0;
        pthread_detach(listener);
    }
    LOGI("%s at %s, %d sizes", name, path, cam->sizes);
    return 1;
}

#define LONGEST 4096

static void spans(const struct camera_picture *p, uint32_t width, uint32_t height, int *cols, int *rows) {
    int rw = p->rotation % 180 ? p->height : p->width, rh = p->rotation % 180 ? p->width : p->height;
    long crop_w = rw, crop_h = rh;
    if ((long) rw * height > (long) rh * width) crop_w = (long) rh * width / height;
    else crop_h = (long) rw * height / width;
    for (uint32_t x = 0; x < width; x++) cols[x] = (int) ((rw - crop_w) / 2 + (long) x * crop_w / width);
    for (uint32_t y = 0; y < height; y++) rows[y] = (int) ((rh - crop_h) / 2 + (long) y * crop_h / height);
}

static inline void source(const struct camera_picture *p, int rx, int ry, int *sx, int *sy) {
    switch (p->rotation) {
    case 90: *sx = ry, *sy = p->height - 1 - rx; break;
    case 180: *sx = p->width - 1 - rx, *sy = p->height - 1 - ry; break;
    case 270: *sx = p->width - 1 - ry, *sy = rx; break;
    default: *sx = rx, *sy = ry;
    }
}

static void paint(const struct shape *c, uint8_t *to, const struct camera_picture *p) {
    static int cols[LONGEST], rows[LONGEST];
    uint32_t w = c->width, h = c->height;
    if (w > LONGEST || h > LONGEST) return;
    spans(p, w, h, cols, rows);
    int straight = p->rotation == 0 && (uint32_t) p->width == w && (uint32_t) p->height == h;
    uint8_t *u_plane = to + w * h, *v_plane = u_plane + w * h / 4;
    for (uint32_t y = 0; y < h; y++) {
        uint8_t *row = c->fourcc == V4L2_PIX_FMT_YUYV ? to + y * w * 2 : to + y * w;
        if (straight && c->fourcc != V4L2_PIX_FMT_YUYV) memcpy(row, p->y + (size_t) y * p->y_row, w);
        if (straight && c->fourcc != V4L2_PIX_FMT_YUYV && y % 2) continue;
        for (uint32_t x = 0; x < w; x += 2) {
            int sx, sy, tx, ty;
            source(p, cols[x], rows[y], &sx, &sy);
            source(p, cols[x + 1], rows[y], &tx, &ty);
            size_t chroma = (size_t) (sy / 2) * p->uv_row + (size_t) (sx / 2) * p->uv_step;
            uint8_t u = p->u[chroma], v = p->v[chroma];
            if (c->fourcc == V4L2_PIX_FMT_YUYV) {
                row[x * 2] = p->y[(size_t) sy * p->y_row + sx];
                row[x * 2 + 1] = u;
                row[x * 2 + 2] = p->y[(size_t) ty * p->y_row + tx];
                row[x * 2 + 3] = v;
                continue;
            }
            if (!straight) {
                row[x] = p->y[(size_t) sy * p->y_row + sx];
                row[x + 1] = p->y[(size_t) ty * p->y_row + tx];
            }
            if (y % 2) continue;
            if (c->fourcc == V4L2_PIX_FMT_NV12) {
                uint8_t *uv = u_plane + (y / 2) * w + x;
                uv[0] = u;
                uv[1] = v;
            } else {
                u_plane[(y / 2) * (w / 2) + x / 2] = u;
                v_plane[(y / 2) * (w / 2) + x / 2] = v;
            }
        }
    }
}

void camera_picture(int camera, const struct camera_picture *p) {
    if (camera < 0 || camera >= CAMERAS || p->width < 2 || p->height < 2) return;
    pthread_mutex_lock(&lock);
    struct client *c = cameras[camera].owner;
    int index = -1;
    for (int i = 0; c && i < c->count && index < 0; i++) if (c->buffers[i].state == QUEUED) index = i;
    if (c) c->sequence++;
    if (index < 0) {
        pthread_mutex_unlock(&lock);
        return;
    }
    struct buffer *b = &c->buffers[index];
    const struct shape *sh = shape_of(c);
    paint(sh, b->map, p);
    struct timespec now;
    clock_gettime(CLOCK_MONOTONIC, &now);
    b->state = OUT;
    b->used = sh->size;
    b->sequence = c->sequence - 1;
    b->time = (struct timeval) {.tv_sec = now.tv_sec, .tv_usec = now.tv_nsec / 1000};
    struct device_frame f = {.index = (uint32_t) index, .flags = V4L2_BUF_FLAG_MAPPED | V4L2_BUF_FLAG_TIMESTAMP_MONOTONIC | V4L2_BUF_FLAG_TSTAMP_SRC_SOE, .sequence = b->sequence, .planes = 1, .seconds = now.tv_sec, .micros = now.tv_nsec / 1000};
    f.used[0] = sh->size;
    f.length = sh->size;
    f.offset = DEVICE_MAP_FROM + (uint32_t) index * BUFFER_SPAN;
    if (send(c->stream, &f, sizeof f, MSG_NOSIGNAL | MSG_DONTWAIT) != (ssize_t) sizeof f) b->state = QUEUED;
    pthread_mutex_unlock(&lock);
}
