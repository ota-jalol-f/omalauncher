#include <android/log.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/dma-buf.h>
#include <linux/dma-heap.h>
#include <linux/videodev2.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <poll.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include <sys/eventfd.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <time.h>
#include <unistd.h>
#include "decoder.h"
#include "device_wire.h"
#include "videodevice.h"

#define TAG "videodevice"
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define ALIGNED(n, to) (((n) + (to) - 1) & ~((to) - 1))
#define MAJOR_VIDEO 81
#define DEVICES 128
#define EVENTS 16
#define BUFFERS 64
#define TIMES 1024
#define CAPTURE_MAP 0x4000000u
#define LEAST_CAPTURES 6
#define LARGEST 8192

#ifndef V4L2_PIX_FMT_AV1
#define V4L2_PIX_FMT_AV1 v4l2_fourcc('A', 'V', '0', '1')
#endif

enum { FREE, QUEUED, TAKEN, DONE };

struct memory {
    int fd, state, mapped;
    size_t size;
    uint8_t *map;
    ino_t inode;
    struct target target;
    uint32_t used;
    struct timeval time;
};

struct ring {
    int at[BUFFERS + 4], first, count;
};

struct queue {
    struct memory buffers[BUFFERS];
    struct ring ready, done;
    int count, streaming, kind;
};

struct geometry {
    uint32_t fourcc, width, height, stride, size, shown_width, shown_height;
};

struct device {
    int used, key, stream, waits, codec;
    uint32_t out_size, out_width, out_height;
    struct queue out, cap;
    struct geometry shape, wanted;
    int shaped, reshape, epoch, ended, starting, event_count, priority, want_shape, want_end, threads, broken;
    struct decoder *decoder;
    atomic_int stop, hurry;
    pthread_mutex_t lock, feeding, draining;
    pthread_cond_t changed;
    pthread_t feeder, drainer;
    struct v4l2_event events[EVENTS];
    struct timeval times[TIMES];
    uint64_t fed;
    uint32_t sequence, event_sequence, colours[4];
};

static const struct { int codec; uint32_t fourcc; const char *name; } codecs[] = {
    {CODEC_H264, V4L2_PIX_FMT_H264, "H.264"}, {CODEC_HEVC, V4L2_PIX_FMT_HEVC, "HEVC"}, {CODEC_VP8, V4L2_PIX_FMT_VP8, "VP8"},
    {CODEC_VP9, V4L2_PIX_FMT_VP9, "VP9"}, {CODEC_AV1, V4L2_PIX_FMT_AV1, "AV1"},
};

static const struct { uint32_t id; int codec; uint32_t menu; int32_t most, usual; const char *name; } profiles[] = {
    {V4L2_CID_MPEG_VIDEO_H264_PROFILE, CODEC_H264, 1 << 0 | 1 << 1 | 1 << 2 | 1 << 4, 4, 4, "H264 Profile"},
    {V4L2_CID_MPEG_VIDEO_VP9_PROFILE, CODEC_VP9, 1 << 0, 0, 0, "VP9 Profile"},
    {V4L2_CID_MPEG_VIDEO_HEVC_PROFILE, CODEC_HEVC, 1 << 0, 0, 0, "HEVC Profile"},
};

static struct device *devices[DEVICES];
static int bell = -1;
static pthread_mutex_t devicesLock = PTHREAD_MUTEX_INITIALIZER;

static void ring_put(struct ring *r, int v) {
    r->at[(r->first + r->count++) % (BUFFERS + 4)] = v;
}

static int ring_take(struct ring *r) {
    if (!r->count) return -1;
    int v = r->at[r->first];
    r->first = (r->first + 1) % (BUFFERS + 4);
    r->count--;
    return v;
}

static int is_output(uint32_t type) {
    return type == V4L2_BUF_TYPE_VIDEO_OUTPUT_MPLANE;
}

static int is_capture(uint32_t type) {
    return type == V4L2_BUF_TYPE_VIDEO_CAPTURE_MPLANE;
}

static struct geometry geometry_of(uint32_t width, uint32_t height, uint32_t shown_width, uint32_t shown_height, uint32_t fourcc) {
    struct geometry g = {.fourcc = fourcc, .width = ALIGNED(width, 16), .height = ALIGNED(height, 16), .shown_width = shown_width, .shown_height = shown_height};
    g.stride = ALIGNED(g.width * (fourcc == V4L2_PIX_FMT_P010 ? 2 : 1), 256);
    g.size = ALIGNED(g.stride * g.height * 3 / 2, 4096);
    return g;
}

static void memory_free(struct memory *m) {
    if (m->target.fd >= 0 && m->target.size) target_close(&m->target);
    if (m->map) munmap(m->map, m->size);
    if (m->fd >= 0) close(m->fd);
    *m = (struct memory) {.fd = -1, .target.fd = -1};
}

static void queue_clear(struct queue *q) {
    for (int i = 0; i < q->count; i++) q->buffers[i].state = FREE;
    q->ready = q->done = (struct ring) {0};
}

static void queue_free(struct queue *q) {
    queue_clear(q);
    for (int i = 0; i < q->count; i++) memory_free(&q->buffers[i]);
    q->count = 0;
}

static int allocate(size_t size) {
    int heap = open("/dev/dma_heap/system", O_RDONLY | O_CLOEXEC);
    if (heap < 0) return -1;
    struct dma_heap_allocation_data ask = {.len = size, .fd_flags = O_RDWR | O_CLOEXEC};
    int r = ioctl(heap, DMA_HEAP_IOCTL_ALLOC, &ask);
    close(heap);
    return r == 0 ? (int) ask.fd : -1;
}

static void add_event(struct device *d, struct v4l2_event event) {
    if (d->event_count == EVENTS) return;
    clock_gettime(CLOCK_MONOTONIC, &event.timestamp);
    event.sequence = d->event_sequence++;
    d->events[d->event_count++] = event;
    if (d->event_count == 1) send(d->stream, "e", 1, MSG_OOB | MSG_NOSIGNAL);
}

static void input_free(struct device *d) {
    char nothing[4096];
    while (recv(d->stream, nothing, sizeof nothing, MSG_DONTWAIT) > 0) {}
}

static void input_done(struct device *d, int index) {
    d->out.buffers[index].state = DONE;
    ring_put(&d->out.done, index);
    if (d->out.done.count > 1) return;
    input_free(d);
    uint64_t one = 1;
    if (write(bell, &one, sizeof one) < 0) LOGW("bell: %s", strerror(errno));
}

static void send_frame(struct device *d, int index, uint32_t used, uint32_t flags, struct timeval time) {
    struct device_frame f = {
        .index = (uint32_t) index, .flags = V4L2_BUF_FLAG_TIMESTAMP_COPY | flags, .sequence = d->sequence++, .planes = 1, .seconds = time.tv_sec, .micros = time.tv_usec, .used = {used},
    };
    d->cap.buffers[index].state = TAKEN;
    if (send(d->stream, &f, sizeof f, MSG_NOSIGNAL) != (ssize_t) sizeof f) atomic_store(&d->stop, 1);
}

static int capture_ready(struct device *d, int epoch) {
    while (!atomic_load(&d->stop) && d->epoch == epoch && !(d->cap.streaming && !d->reshape && d->cap.ready.count)) pthread_cond_wait(&d->changed, &d->lock);
    return atomic_load(&d->stop) || d->epoch != epoch ? -1 : ring_take(&d->cap.ready);
}

static int same_shape(const struct geometry *a, const struct geometry *b) {
    return a->fourcc == b->fourcc && a->width == b->width && a->height == b->height && a->shown_width == b->shown_width && a->shown_height == b->shown_height;
}

static void reshape(struct device *d, const struct geometry *now, int epoch) {
    int known = d->shaped, running = d->cap.streaming;
    d->shaped = 1;
    if ((known || running) && same_shape(now, &d->shape)) return;
    if (running && known) {
        int i = capture_ready(d, epoch);
        if (i >= 0) send_frame(d, i, 0, V4L2_BUF_FLAG_LAST, (struct timeval) {0});
    }
    d->shape = *now;
    d->reshape = 1;
    LOGI("pictures are %ux%u, shown %ux%u %.4s", now->width, now->height, now->shown_width, now->shown_height, (const char *) &now->fourcc);
    if (d->want_shape) add_event(d, (struct v4l2_event) {.type = V4L2_EVENT_SOURCE_CHANGE, .u.src_change.changes = V4L2_EVENT_SRC_CH_RESOLUTION});
    if (!running) d->reshape = 0;
}

static void *drain(void *arg) {
    struct device *d = arg;
    while (!atomic_load(&d->stop)) {
        struct next n;
        pthread_mutex_lock(&d->lock);
        while (d->ended && !atomic_load(&d->stop)) pthread_cond_wait(&d->changed, &d->lock);
        int epoch = d->epoch;
        pthread_mutex_unlock(&d->lock);
        if (atomic_load(&d->hurry)) {
            usleep(1000);
            continue;
        }
        pthread_mutex_lock(&d->draining);
        int kind = decoder_next(d->decoder, &n);
        pthread_mutex_unlock(&d->draining);
        pthread_mutex_lock(&d->lock);
        if (kind == NEXT_BROKEN && d->epoch == epoch) {
            d->broken = 1;
            atomic_store(&d->stop, 1);
            shutdown(d->stream, SHUT_RDWR);
        } else if (kind == NEXT_END && d->epoch == epoch) {
            int i = capture_ready(d, epoch);
            if (i >= 0) {
                send_frame(d, i, 0, V4L2_BUF_FLAG_LAST, (struct timeval) {0});
                if (d->want_end) add_event(d, (struct v4l2_event) {.type = V4L2_EVENT_EOS});
                d->ended = 1;
            }
        } else if (kind == NEXT_PICTURE && d->epoch == epoch) {
            struct shape s = decoder_shape(d->decoder);
            struct geometry now = geometry_of((uint32_t) s.width, (uint32_t) s.height, (uint32_t) (s.right - s.left + 1), (uint32_t) (s.bottom - s.top + 1), n.deep ? V4L2_PIX_FMT_P010 : V4L2_PIX_FMT_NV12);
            reshape(d, &now, epoch);
            int i = capture_ready(d, epoch);
            if (i >= 0) {
                struct memory *m = &d->cap.buffers[i];
                int ok = decoder_copy(d->decoder, &n, &m->target);
                if (m->mapped) {
                    struct dma_buf_sync sync = {.flags = DMA_BUF_SYNC_START | DMA_BUF_SYNC_READ};
                    ioctl(m->fd, DMA_BUF_IOCTL_SYNC, &sync);
                    sync.flags = DMA_BUF_SYNC_END | DMA_BUF_SYNC_READ;
                    ioctl(m->fd, DMA_BUF_IOCTL_SYNC, &sync);
                }
                send_frame(d, i, d->shape.stride * d->shape.height * 3 / 2, ok ? 0 : V4L2_BUF_FLAG_ERROR, d->times[n.time % TIMES]);
            }
        }
        pthread_mutex_unlock(&d->lock);
        pthread_mutex_lock(&d->draining);
        decoder_done(d->decoder, &n);
        pthread_mutex_unlock(&d->draining);
    }
    return NULL;
}

static void *feed(void *arg) {
    struct device *d = arg;
    pthread_mutex_lock(&d->lock);
    while (!atomic_load(&d->stop)) {
        if (!d->out.streaming || !d->out.ready.count || d->ended || d->starting) {
            pthread_cond_wait(&d->changed, &d->lock);
            continue;
        }
        int i = ring_take(&d->out.ready), epoch = d->epoch;
        if (i < 0 || i == BUFFERS) {
            d->starting = 1;
            pthread_mutex_unlock(&d->lock);
            pthread_mutex_lock(&d->feeding);
            decoder_end(d->decoder, &d->hurry);
            pthread_mutex_unlock(&d->feeding);
            pthread_mutex_lock(&d->lock);
            continue;
        }
        struct memory *m = &d->out.buffers[i];
        m->state = TAKEN;
        uint64_t seq = ++d->fed;
        d->times[seq % TIMES] = m->time;
        size_t size = m->used;
        pthread_mutex_unlock(&d->lock);
        pthread_mutex_lock(&d->feeding);
        size_t index;
        uint8_t *to = d->epoch == epoch ? decoder_room(d->decoder, size, &index, &d->hurry) : NULL;
        if (to) {
            memcpy(to, m->map, size);
            decoder_queue(d->decoder, index, size, seq);
        }
        pthread_mutex_unlock(&d->feeding);
        pthread_mutex_lock(&d->lock);
        if (d->epoch == epoch && m->state == TAKEN) {
            input_done(d, i);
            pthread_cond_broadcast(&d->changed);
        }
    }
    pthread_mutex_unlock(&d->lock);
    return NULL;
}

static int need_decoder(struct device *d) {
    if (d->decoder) return 1;
    if (d->codec < 0) return 0;
    uint32_t width = d->out_width ? d->out_width : 1920, height = d->out_height ? d->out_height : 1088;
    d->decoder = decoder_open(d->codec, width, height, 0, 0);
    if (!d->decoder) return 0;
    d->threads = pthread_create(&d->feeder, NULL, feed, d) == 0 && pthread_create(&d->drainer, NULL, drain, d) == 0;
    return d->threads;
}

static void restart(struct device *d) {
    d->epoch++;
    d->ended = d->starting = 0;
    atomic_store(&d->hurry, 1);
    pthread_cond_broadcast(&d->changed);
    if (!d->decoder) {
        atomic_store(&d->hurry, 0);
        return;
    }
    pthread_mutex_unlock(&d->lock);
    pthread_mutex_lock(&d->feeding);
    pthread_mutex_lock(&d->draining);
    decoder_flush(d->decoder);
    atomic_store(&d->hurry, 0);
    pthread_mutex_unlock(&d->draining);
    pthread_mutex_unlock(&d->feeding);
    pthread_mutex_lock(&d->lock);
}

static void describe(struct device *d, struct v4l2_format *f) {
    struct v4l2_pix_format_mplane *p = &f->fmt.pix_mp;
    uint32_t type = f->type;
    *f = (struct v4l2_format) {.type = type};
    p->field = V4L2_FIELD_NONE;
    p->colorspace = d->colours[0];
    p->ycbcr_enc = (uint8_t) d->colours[1];
    p->quantization = (uint8_t) d->colours[2];
    p->xfer_func = (uint8_t) d->colours[3];
    p->num_planes = 1;
    if (is_output(type)) {
        for (size_t i = 0; i < sizeof codecs / sizeof *codecs; i++) if (codecs[i].codec == d->codec) p->pixelformat = codecs[i].fourcc;
        p->width = d->out_width;
        p->height = d->out_height;
        p->plane_fmt[0].sizeimage = d->out_size;
    } else {
        p->pixelformat = d->shape.fourcc;
        p->width = d->shape.width;
        p->height = d->shape.height;
        p->plane_fmt[0].bytesperline = d->shape.stride;
        p->plane_fmt[0].sizeimage = d->shape.size;
    }
}

static int set_format(struct device *d, struct v4l2_format *f, int keep) {
    struct v4l2_pix_format_mplane p = f->fmt.pix_mp;
    struct device then = {.codec = d->codec, .shape = d->shape, .out_width = p.width, .out_height = p.height};
    memcpy(then.colours, d->colours, sizeof then.colours);
    if (is_output(f->type)) {
        if (keep && d->out.count) return -EBUSY;
        int codec = -1;
        for (size_t i = 0; i < sizeof codecs / sizeof *codecs; i++) if (codecs[i].fourcc == p.pixelformat && decoder_known(codecs[i].codec)) codec = codecs[i].codec;
        for (size_t i = 0; codec < 0 && i < sizeof codecs / sizeof *codecs; i++) if (decoder_known(codecs[i].codec)) codec = codecs[i].codec;
        uint32_t size = p.plane_fmt[0].sizeimage, usual = p.width * p.height;
        if (size < 1u << 20) size = usual > 1u << 21 ? usual : 1u << 21;
        then.codec = codec;
        if (p.colorspace) memcpy(then.colours, (const uint32_t[]) {p.colorspace, p.ycbcr_enc, p.quantization, p.xfer_func}, sizeof then.colours);
        then.out_size = ALIGNED(size > 1u << 26 ? 1u << 26 : size, 4096);
        int given = p.width >= 16 && p.height >= 16;
        then.out_width = !given ? 1920 : p.width > LARGEST ? LARGEST : p.width;
        then.out_height = !given ? 1088 : p.height > LARGEST ? LARGEST : p.height;
        if (!d->shaped) then.shape = geometry_of(then.out_width, then.out_height, then.out_width, then.out_height, V4L2_PIX_FMT_NV12);
    } else {
        if (keep && d->cap.count) return -EBUSY;
        uint32_t fourcc = d->shaped ? d->shape.fourcc : p.pixelformat == V4L2_PIX_FMT_P010 ? V4L2_PIX_FMT_P010 : V4L2_PIX_FMT_NV12;
        if (!d->shaped && p.width >= 16 && p.height >= 16 && p.width <= LARGEST && p.height <= LARGEST) then.shape = geometry_of(p.width, p.height, p.width, p.height, fourcc);
    }
    if (keep) {
        d->shape = then.shape;
        if (is_output(f->type)) {
            d->codec = then.codec;
            memcpy(d->colours, then.colours, sizeof d->colours);
            d->out_size = then.out_size;
            d->out_width = then.out_width;
            d->out_height = then.out_height;
        }
    }
    describe(&then, f);
    return 0;
}

static struct target target_for(const struct geometry *g, int fd) {
    return (struct target) {.fd = fd, .size = (size_t) g->stride * g->height * 3 / 2, .width = g->width, .height = g->height, .stride = g->stride, .uv_offset = g->stride * g->height, .deep = g->fourcc == V4L2_PIX_FMT_P010};
}

static int add_buffers(struct device *d, struct queue *q, int count, uint32_t size) {
    if (!need_decoder(d)) return -EINVAL;
    for (; q->count < count; q->count++) {
        struct memory *m = &q->buffers[q->count];
        *m = (struct memory) {.fd = -1, .target.fd = -1};
        if (q->kind == V4L2_MEMORY_DMABUF) continue;
        m->size = ALIGNED(size, 4096u);
        if (q == &d->out) {
            m->fd = allocate(m->size);
            if (m->fd < 0) break;
            m->map = mmap(NULL, m->size, PROT_READ, MAP_SHARED, m->fd, 0);
            if (m->map == MAP_FAILED) m->map = NULL;
            if (!m->map) break;
        } else {
            m->fd = allocate(m->size);
            if (m->fd < 0) break;
            m->target = target_for(&d->shape, fcntl(m->fd, F_DUPFD_CLOEXEC, 0));
            if (!target_open(d->decoder, &m->target)) break;
        }
    }
    if (q->count < count) memory_free(&q->buffers[q->count]);
    return 0;
}

static int request(struct device *d, struct v4l2_requestbuffers *r) {
    struct queue *q = is_output(r->type) ? &d->out : &d->cap;
    r->flags = 0;
    r->capabilities = V4L2_BUF_CAP_SUPPORTS_MMAP | (is_output(r->type) ? 0 : V4L2_BUF_CAP_SUPPORTS_DMABUF);
    if (r->memory != V4L2_MEMORY_MMAP && !(r->memory == V4L2_MEMORY_DMABUF && is_capture(r->type))) return -EINVAL;
    if (q->streaming) return -EBUSY;
    queue_free(q);
    q->kind = (int) r->memory;
    if (!r->count) {
        if (q == &d->cap) d->reshape = 0;
        return 0;
    }
    int count = r->count > BUFFERS ? BUFFERS : (int) r->count;
    if (q == &d->cap && count < LEAST_CAPTURES) count = LEAST_CAPTURES;
    int refused = add_buffers(d, q, count, q == &d->out ? d->out_size : d->shape.size);
    if (refused) return refused;
    r->count = (uint32_t) q->count;
    return q->count ? 0 : -ENOMEM;
}

static int create(struct v4l2_create_buffers *c, struct device *d) {
    struct queue *q = is_output(c->format.type) ? &d->out : is_capture(c->format.type) ? &d->cap : NULL;
    if (!q) return -EINVAL;
    c->flags = 0;
    memset(c->reserved, 0, sizeof c->reserved);
    c->capabilities = V4L2_BUF_CAP_SUPPORTS_MMAP | (q == &d->out ? 0 : V4L2_BUF_CAP_SUPPORTS_DMABUF);
    c->index = (uint32_t) q->count;
    if (c->memory != V4L2_MEMORY_MMAP && !(c->memory == V4L2_MEMORY_DMABUF && q == &d->cap)) return -EINVAL;
    if (q->count && q->kind != (int) c->memory) return -EINVAL;
    if (!c->count) return 0;
    if (c->format.fmt.pix_mp.num_planes != 1 || c->format.fmt.pix_mp.plane_fmt[0].sizeimage < (q == &d->out ? d->out_size : d->shape.size)) return -EINVAL;
    int before = q->count, count = before + (int) (c->count > BUFFERS ? BUFFERS : c->count);
    q->kind = (int) c->memory;
    int refused = add_buffers(d, q, count > BUFFERS ? BUFFERS : count, c->format.fmt.pix_mp.plane_fmt[0].sizeimage);
    if (refused) return refused;
    c->count = (uint32_t) (q->count - before);
    return c->count ? 0 : -ENOMEM;
}

static int fill(struct device *d, struct v4l2_buffer *b, struct v4l2_plane *planes, uint32_t room) {
    struct queue *q = is_output(b->type) ? &d->out : &d->cap;
    if (b->index >= (uint32_t) q->count || !room) return -EINVAL;
    struct memory *m = &q->buffers[b->index];
    b->memory = (uint32_t) q->kind;
    b->flags = V4L2_BUF_FLAG_TIMESTAMP_COPY | (m->state == QUEUED || m->state == TAKEN ? V4L2_BUF_FLAG_QUEUED : 0) | (m->state == DONE ? V4L2_BUF_FLAG_DONE : 0) | (m->mapped ? V4L2_BUF_FLAG_MAPPED : 0);
    b->field = V4L2_FIELD_NONE;
    b->length = 1;
    planes[0].length = m->size ? (uint32_t) m->size : d->shape.size;
    if (q == &d->out) b->timestamp = m->time;
    planes[0].m.mem_offset = DEVICE_MAP_FROM + (q == &d->out ? 0 : CAPTURE_MAP) + (b->index << 16);
    planes[0].bytesused = q == &d->out ? m->used : 0;
    return 0;
}

static int enqueue(struct device *d, struct v4l2_buffer *b, struct v4l2_plane *planes, uint32_t room, int fd) {
    struct queue *q = is_output(b->type) ? &d->out : &d->cap;
    if (b->index >= (uint32_t) q->count || !room || b->memory != (uint32_t) q->kind) return -EINVAL;
    struct memory *m = &q->buffers[b->index];
    if (q == &d->out) {
        if (m->state != FREE) return -EINVAL;
        uint32_t skip = planes[0].data_offset, used = planes[0].bytesused;
        if (used > m->size || skip) return -EINVAL;
        m->used = used;
        m->time = b->timestamp;
        m->state = QUEUED;
        ring_put(&q->ready, (int) b->index);
        if (!used) {
            ring_take(&q->ready);
            input_done(d, (int) b->index);
            ring_put(&q->ready, BUFFERS);
        }
    } else {
        if (m->state == QUEUED) return -EINVAL;
        if (q->kind == V4L2_MEMORY_DMABUF) {
            struct stat st;
            if (fd < 0 || fstat(fd, &st) != 0) return -EINVAL;
            if (m->inode != st.st_ino || !m->target.size) {
                if (m->target.size) target_close(&m->target);
                m->inode = st.st_ino;
                m->target = target_for(&d->shape, fcntl(fd, F_DUPFD_CLOEXEC, 0));
                if (!target_open(d->decoder, &m->target)) return -EINVAL;
            }
        }
        m->state = QUEUED;
        ring_put(&q->ready, (int) b->index);
    }
    b->flags = V4L2_BUF_FLAG_TIMESTAMP_COPY | V4L2_BUF_FLAG_QUEUED | (m->mapped ? V4L2_BUF_FLAG_MAPPED : 0);
    if (b->field == V4L2_FIELD_ANY) b->field = V4L2_FIELD_NONE;
    pthread_cond_broadcast(&d->changed);
    return 0;
}

static int dequeue_output(struct device *d, struct v4l2_buffer *b, struct v4l2_plane *planes, uint32_t room) {
    while (!d->out.done.count) {
        if (!d->out.streaming) return -EINVAL;
        if (!d->waits) return -EAGAIN;
        if (atomic_load(&d->stop)) return -ENODEV;
        pthread_cond_wait(&d->changed, &d->lock);
    }
    int i = ring_take(&d->out.done);
    struct memory *m = &d->out.buffers[i];
    m->state = FREE;
    b->index = (uint32_t) i;
    b->timestamp = m->time;
    int r = fill(d, b, planes, room);
    m->used = 0;
    return r ? r : !d->out.done.count;
}

static int stream(struct device *d, uint32_t type, int on) {
    struct queue *q = is_output(type) ? &d->out : &d->cap;
    if (on) {
        if (!q->count) return -EINVAL;
        if (!need_decoder(d)) return -EINVAL;
        q->streaming = 1;
        if (q == &d->cap) d->reshape = 0;
        pthread_cond_broadcast(&d->changed);
        return 0;
    }
    int was = q->streaming;
    q->streaming = 0;
    if (q == &d->out && was) restart(d);
    queue_clear(q);
    pthread_cond_broadcast(&d->changed);
    return q == &d->out;
}

static int32_t control_value(const struct device *d, uint32_t id, int *known) {
    *known = 1;
    if (id == V4L2_CID_MIN_BUFFERS_FOR_CAPTURE) return LEAST_CAPTURES;
    for (size_t i = 0; i < sizeof profiles / sizeof *profiles; i++) if (profiles[i].id == id) return profiles[i].usual;
    return *known = 0;
}

static int query_control(struct v4l2_queryctrl *c) {
    static const struct { uint32_t id; const char *name; } classes[] = {{V4L2_CID_USER_CLASS, "User Controls"}, {V4L2_CID_CODEC_CLASS, "Codec Controls"}};
    uint32_t id = c->id & V4L2_CTRL_ID_MASK;
    int after = (c->id & V4L2_CTRL_FLAG_NEXT_CTRL) != 0;
    uint32_t best = 0;
    for (int i = 0; i < 2; i++) if ((after ? classes[i].id > id : classes[i].id == id) && (!best || classes[i].id < best)) best = classes[i].id;
    if ((after ? V4L2_CID_MIN_BUFFERS_FOR_CAPTURE > id : V4L2_CID_MIN_BUFFERS_FOR_CAPTURE == id) && (!best || V4L2_CID_MIN_BUFFERS_FOR_CAPTURE < best)) best = V4L2_CID_MIN_BUFFERS_FOR_CAPTURE;
    for (size_t i = 0; i < sizeof profiles / sizeof *profiles; i++) {
        uint32_t own = profiles[i].id;
        if (decoder_known(profiles[i].codec) && (after ? own > id : own == id) && (!best || own < best)) best = own;
    }
    if (!best) return -EINVAL;
    for (int i = 0; i < 2; i++) if (classes[i].id == best) {
        *c = (struct v4l2_queryctrl) {.id = best, .type = V4L2_CTRL_TYPE_CTRL_CLASS, .flags = V4L2_CTRL_FLAG_READ_ONLY | V4L2_CTRL_FLAG_WRITE_ONLY};
        strcpy((char *) c->name, classes[i].name);
        return 0;
    }
    *c = (struct v4l2_queryctrl) {.id = best, .step = 1};
    if (best == V4L2_CID_MIN_BUFFERS_FOR_CAPTURE) {
        c->type = V4L2_CTRL_TYPE_INTEGER;
        strcpy((char *) c->name, "Min Number of Capture Buffers");
        c->minimum = 1;
        c->maximum = BUFFERS;
        c->default_value = LEAST_CAPTURES;
        c->flags = V4L2_CTRL_FLAG_READ_ONLY | V4L2_CTRL_FLAG_VOLATILE;
        return 0;
    }
    for (size_t i = 0; i < sizeof profiles / sizeof *profiles; i++) if (profiles[i].id == best) {
        c->type = V4L2_CTRL_TYPE_MENU;
        strcpy((char *) c->name, profiles[i].name);
        c->maximum = profiles[i].most;
        c->default_value = profiles[i].usual;
        c->flags = V4L2_CTRL_FLAG_READ_ONLY;
    }
    return 0;
}

static int query_menu(struct v4l2_querymenu *m) {
    for (size_t i = 0; i < sizeof profiles / sizeof *profiles; i++) if (profiles[i].id == m->id && m->index <= (uint32_t) profiles[i].most && profiles[i].menu >> m->index & 1) {
        strcpy((char *) m->name, profiles[i].name);
        m->reserved = 0;
        return 0;
    }
    return -EINVAL;
}

static int enumerate(struct v4l2_fmtdesc *f) {
    uint32_t index = f->index, type = f->type;
    if (is_capture(type)) {
        static const uint32_t pictures[] = {V4L2_PIX_FMT_NV12, V4L2_PIX_FMT_P010};
        if (index >= 2) return -EINVAL;
        *f = (struct v4l2_fmtdesc) {.index = index, .type = type, .pixelformat = pictures[index]};
        strcpy((char *) f->description, index ? "10-bit Y/UV 4:2:0" : "Y/UV 4:2:0");
        return 0;
    }
    if (!is_output(type)) return -EINVAL;
    for (size_t i = 0, n = 0; i < sizeof codecs / sizeof *codecs; i++) {
        if (!decoder_known(codecs[i].codec) || n++ != index) continue;
        *f = (struct v4l2_fmtdesc) {.index = index, .type = type, .flags = V4L2_FMT_FLAG_COMPRESSED | V4L2_FMT_FLAG_DYN_RESOLUTION, .pixelformat = codecs[i].fourcc};
        strcpy((char *) f->description, codecs[i].name);
        return 0;
    }
    return -EINVAL;
}

static int most_important(void) {
    int most = V4L2_PRIORITY_UNSET;
    for (int i = 0; i < DEVICES; i++) if (devices[i] && devices[i]->priority > most) most = devices[i]->priority;
    return most;
}

static int changes_device(uint32_t command) {
    return command == VIDIOC_S_FMT || command == VIDIOC_REQBUFS || command == VIDIOC_CREATE_BUFS || command == VIDIOC_STREAMON || command == VIDIOC_STREAMOFF || command == VIDIOC_S_PRIORITY || command == VIDIOC_S_CTRL || command == VIDIOC_S_EXT_CTRLS ||
        command == VIDIOC_DECODER_CMD;
}

static int handle(struct device *d, uint32_t command, uint8_t *body, uint32_t size, int fd, int *give) {
    uint32_t own = _IOC_SIZE(command), more = size - own;
    struct v4l2_plane *planes = (struct v4l2_plane *) (body + own);
    uint32_t room = more / sizeof(struct v4l2_plane);
    if (changes_device(command) && most_important() > d->priority) return -EBUSY;
    switch (command) {
        case VIDIOC_QUERYCAP: {
            struct v4l2_capability *c = (void *) body;
            *c = (struct v4l2_capability) {.version = 0x060c00, .capabilities = V4L2_CAP_VIDEO_M2M_MPLANE | V4L2_CAP_STREAMING | V4L2_CAP_EXT_PIX_FORMAT | V4L2_CAP_DEVICE_CAPS, .device_caps = V4L2_CAP_VIDEO_M2M_MPLANE | V4L2_CAP_STREAMING | V4L2_CAP_EXT_PIX_FORMAT};
            strcpy((char *) c->driver, "omalauncher");
            strcpy((char *) c->card, "Phone video decoder");
            strcpy((char *) c->bus_info, "platform:omalauncher");
            return 0;
        }
        case VIDIOC_ENUM_FMT: return enumerate((void *) body);
        case VIDIOC_ENUM_FRAMESIZES: {
            struct v4l2_frmsizeenum *f = (void *) body;
            int known = f->pixel_format == V4L2_PIX_FMT_NV12 || f->pixel_format == V4L2_PIX_FMT_P010;
            for (size_t i = 0; i < sizeof codecs / sizeof *codecs; i++) known |= codecs[i].fourcc == f->pixel_format && decoder_known(codecs[i].codec);
            if (f->index || !known) return -EINVAL;
            *f = (struct v4l2_frmsizeenum) {.pixel_format = f->pixel_format, .type = V4L2_FRMSIZE_TYPE_STEPWISE, .stepwise = {96, LARGEST, 2, 96, LARGEST, 2}};
            return 0;
        }
        case VIDIOC_G_FMT: {
            struct v4l2_format *f = (void *) body;
            if (!is_output(f->type) && !is_capture(f->type)) return -EINVAL;
            describe(d, f);
            return 0;
        }
        case VIDIOC_S_FMT: case VIDIOC_TRY_FMT: {
            struct v4l2_format *f = (void *) body;
            return is_output(f->type) || is_capture(f->type) ? set_format(d, f, command == VIDIOC_S_FMT) : -EINVAL;
        }
        case VIDIOC_REQBUFS: {
            struct v4l2_requestbuffers *r = (void *) body;
            return is_output(r->type) || is_capture(r->type) ? request(d, r) : -EINVAL;
        }
        case VIDIOC_QUERYBUF: case VIDIOC_QBUF: case VIDIOC_DQBUF: {
            struct v4l2_buffer *b = (void *) body;
            if (!is_output(b->type) && !is_capture(b->type)) return -EINVAL;
            if (command == VIDIOC_QUERYBUF) return fill(d, b, planes, room);
            if (command == VIDIOC_QBUF) return enqueue(d, b, planes, room, fd);
            if (is_output(b->type)) return dequeue_output(d, b, planes, room);
            return !d->cap.streaming ? -EINVAL : d->ended ? -EPIPE : -EAGAIN;
        }
        case VIDIOC_EXPBUF: {
            struct v4l2_exportbuffer *e = (void *) body;
            struct queue *q = is_output(e->type) ? &d->out : is_capture(e->type) ? &d->cap : NULL;
            if (!q || e->index >= (uint32_t) q->count || e->plane || q->kind != V4L2_MEMORY_MMAP || e->flags & ~(uint32_t) (O_CLOEXEC | O_ACCMODE)) return -EINVAL;
            *give = fcntl(q->buffers[e->index].fd, F_DUPFD_CLOEXEC, 0);
            return *give < 0 ? -errno : 0;
        }
        case VIDIOC_STREAMON: case VIDIOC_STREAMOFF: {
            uint32_t type = *(uint32_t *) body;
            return is_output(type) || is_capture(type) ? stream(d, type, command == VIDIOC_STREAMON) : -EINVAL;
        }
        case VIDIOC_G_SELECTION: {
            struct v4l2_selection *s = (void *) body;
            if (s->type != V4L2_BUF_TYPE_VIDEO_CAPTURE && !is_capture(s->type)) return -EINVAL;
            int shown = s->target == V4L2_SEL_TGT_COMPOSE || s->target == V4L2_SEL_TGT_COMPOSE_DEFAULT;
            if (!shown && s->target != V4L2_SEL_TGT_COMPOSE_BOUNDS && s->target != V4L2_SEL_TGT_COMPOSE_PADDED) return -EINVAL;
            *s = (struct v4l2_selection) {.type = s->type, .target = s->target};
            s->r = (struct v4l2_rect) {0, 0, shown ? d->shape.shown_width : d->shape.width, shown ? d->shape.shown_height : d->shape.height};
            return 0;
        }
        case VIDIOC_SUBSCRIBE_EVENT: case VIDIOC_UNSUBSCRIBE_EVENT: {
            struct v4l2_event_subscription *s = (void *) body;
            int on = command == VIDIOC_SUBSCRIBE_EVENT;
            if (s->type == V4L2_EVENT_SOURCE_CHANGE) d->want_shape = on;
            else if (s->type == V4L2_EVENT_EOS) d->want_end = on;
            else if (s->type == V4L2_EVENT_CTRL) {
                struct v4l2_queryctrl c = {.id = s->id};
                if (query_control(&c) != 0) return -EINVAL;
                if (c.type == V4L2_CTRL_TYPE_CTRL_CLASS) return 0;
                int known;
                struct v4l2_event first = {.type = V4L2_EVENT_CTRL, .id = s->id};
                first.u.ctrl = (struct v4l2_event_ctrl) {
                    .changes = V4L2_EVENT_CTRL_CH_VALUE | V4L2_EVENT_CTRL_CH_FLAGS, .type = c.type, .value = control_value(d, s->id, &known), .flags = c.flags, .minimum = c.minimum, .maximum = c.maximum, .step = c.step, .default_value = c.default_value,
                };
                if (on && s->flags & V4L2_EVENT_SUB_FL_SEND_INITIAL) add_event(d, first);
            }
            else if (s->type == V4L2_EVENT_ALL && !on) d->want_shape = d->want_end = 0;
            else return -EINVAL;
            return 0;
        }
        case VIDIOC_DQEVENT: {
            struct v4l2_event *e = (void *) body;
            if (!d->event_count) return -ENOENT;
            *e = d->events[0];
            e->pending = (uint32_t) --d->event_count;
            memmove(d->events, d->events + 1, sizeof *d->events * (size_t) d->event_count);
            if (d->event_count) send(d->stream, "e", 1, MSG_OOB | MSG_NOSIGNAL);
            return 0;
        }
        case VIDIOC_TRY_DECODER_CMD: case VIDIOC_DECODER_CMD: {
            struct v4l2_decoder_cmd *c = (void *) body;
            if (c->cmd != V4L2_DEC_CMD_STOP && c->cmd != V4L2_DEC_CMD_START) return -EINVAL;
            *c = (struct v4l2_decoder_cmd) {.cmd = c->cmd};
            if (command == VIDIOC_TRY_DECODER_CMD) return 0;
            if (c->cmd == V4L2_DEC_CMD_STOP) {
                if (d->out.streaming && !d->starting && !d->ended) ring_put(&d->out.ready, BUFFERS);
                pthread_cond_broadcast(&d->changed);
            } else if (d->ended) {
                restart(d);
            }
            return 0;
        }
        case VIDIOC_QUERYCTRL: return query_control((void *) body);
        case VIDIOC_QUERY_EXT_CTRL: {
            struct v4l2_query_ext_ctrl *c = (void *) body;
            struct v4l2_queryctrl plain = {.id = c->id & ~V4L2_CTRL_FLAG_NEXT_COMPOUND};
            if ((c->id & V4L2_CTRL_FLAG_NEXT_COMPOUND && !(c->id & V4L2_CTRL_FLAG_NEXT_CTRL)) || query_control(&plain) != 0) return -EINVAL;
            *c = (struct v4l2_query_ext_ctrl) {
                .id = plain.id, .type = plain.type, .minimum = plain.minimum, .maximum = plain.maximum, .step = (uint64_t) plain.step, .default_value = plain.default_value, .flags = plain.flags, .elem_size = 4, .elems = 1,
            };
            memcpy(c->name, plain.name, sizeof c->name);
            return 0;
        }
        case VIDIOC_QUERYMENU: return query_menu((void *) body);
        case VIDIOC_G_CTRL: {
            struct v4l2_control *c = (void *) body;
            int known;
            if (c->id == V4L2_CID_USER_CLASS || c->id == V4L2_CID_CODEC_CLASS) return -EACCES;
            c->value = control_value(d, c->id, &known);
            return known ? 0 : -EINVAL;
        }
        case VIDIOC_S_CTRL: {
            int known;
            uint32_t id = ((struct v4l2_control *) body)->id;
            control_value(d, id, &known);
            return known || id == V4L2_CID_USER_CLASS || id == V4L2_CID_CODEC_CLASS ? -EACCES : -EINVAL;
        }
        case VIDIOC_G_EXT_CTRLS: case VIDIOC_S_EXT_CTRLS: case VIDIOC_TRY_EXT_CTRLS: {
            struct v4l2_ext_controls *all = (void *) body;
            struct v4l2_ext_control *c = (void *) (body + own);
            uint32_t which = all->which;
            if (which && which != V4L2_CTRL_WHICH_DEF_VAL && which != V4L2_CTRL_CLASS_USER && which != V4L2_CTRL_CLASS_CODEC) return -EINVAL;
            if (which == V4L2_CTRL_WHICH_DEF_VAL && command != VIDIOC_G_EXT_CTRLS) return -EINVAL;
            if (!all->count) all->error_idx = 0;
            for (uint32_t i = 0; i < all->count && (i + 1) * sizeof *c <= more; i++) {
                int known;
                int32_t value = control_value(d, c[i].id, &known);
                if (which && which != V4L2_CTRL_WHICH_DEF_VAL && V4L2_CTRL_ID2WHICH(c[i].id) != which) known = 0;
                all->error_idx = command == VIDIOC_TRY_EXT_CTRLS ? i : all->count;
                if (c[i].id == V4L2_CID_USER_CLASS || c[i].id == V4L2_CID_CODEC_CLASS) return -EACCES;
                if (!known) return -EINVAL;
                if (command != VIDIOC_G_EXT_CTRLS) return -EACCES;
                c[i].value = value;
                all->error_idx = 0;
            }
            return 0;
        }
        case VIDIOC_G_PRIORITY: *(uint32_t *) body = (uint32_t) most_important(); return 0;
        case VIDIOC_S_PRIORITY: {
            uint32_t wanted = *(uint32_t *) body;
            if (wanted < V4L2_PRIORITY_BACKGROUND || wanted > V4L2_PRIORITY_RECORD) return -EINVAL;
            d->priority = (int) wanted;
            return 0;
        }
        case VIDIOC_CREATE_BUFS: return create((void *) body, d);
    }
    return -ENOTTY;
}

static int pair(int ends[2]) {
    struct sockaddr_in at = {.sin_family = AF_INET, .sin_addr.s_addr = htonl(INADDR_LOOPBACK)}, peer, own;
    socklen_t n = sizeof at, m = sizeof peer, k = sizeof own;
    int door = socket(AF_INET, SOCK_STREAM | SOCK_CLOEXEC, 0), little = 1024, one = 1;
    setsockopt(door, SOL_SOCKET, SO_RCVBUF, &little, sizeof little);
    ends[0] = socket(AF_INET, SOCK_STREAM | SOCK_CLOEXEC, 0);
    ends[1] = -1;
    if (door >= 0 && ends[0] >= 0 && bind(door, (struct sockaddr *) &at, n) == 0 && listen(door, 4) == 0 && getsockname(door, (struct sockaddr *) &at, &n) == 0 && connect(ends[0], (struct sockaddr *) &at, n) == 0 &&
        getsockname(ends[0], (struct sockaddr *) &own, &k) == 0) {
        for (int i = 0; i < 4 && ends[1] < 0; i++) {
            ends[1] = accept4(door, (struct sockaddr *) &peer, &m, SOCK_CLOEXEC);
            if (ends[1] >= 0 && peer.sin_port != own.sin_port) {
                close(ends[1]);
                ends[1] = -1;
            }
        }
    }
    if (door >= 0) close(door);
    if (ends[1] >= 0) {
        static const char nothing[2048];
        setsockopt(ends[0], SOL_SOCKET, SO_SNDBUF, &little, sizeof little);
        setsockopt(ends[0], IPPROTO_TCP, TCP_NODELAY, &one, sizeof one);
        setsockopt(ends[0], IPPROTO_TCP, TCP_NOTSENT_LOWAT, &one, sizeof one);
        struct linger at_once = {.l_onoff = 1};
        setsockopt(ends[0], SOL_SOCKET, SO_LINGER, &at_once, sizeof at_once);
        while (send(ends[0], nothing, sizeof nothing, MSG_DONTWAIT | MSG_NOSIGNAL) > 0) {}
        return ntohs(own.sin_port);
    }
    if (ends[0] >= 0) close(ends[0]);
    return -1;
}

static void *finish(void *arg) {
    struct device *d = arg;
    atomic_store(&d->stop, 1);
    atomic_store(&d->hurry, 1);
    pthread_mutex_lock(&d->lock);
    d->epoch++;
    pthread_cond_broadcast(&d->changed);
    pthread_mutex_unlock(&d->lock);
    if (d->threads) {
        pthread_join(d->feeder, NULL);
        pthread_join(d->drainer, NULL);
    }
    queue_free(&d->out);
    queue_free(&d->cap);
    decoder_close(d->decoder);
    close(d->stream);
    if (d->sequence) LOGI("closed after %u pictures", d->sequence);
    pthread_mutex_destroy(&d->lock);
    pthread_mutex_destroy(&d->feeding);
    pthread_mutex_destroy(&d->draining);
    pthread_cond_destroy(&d->changed);
    free(d);
    return NULL;
}

static int open_device(uint64_t flags, int minor_number, int *give) {
    int slot = -1, ends[2], one = 1, mark = DEVICE_MARK, number = MAJOR_VIDEO, minor = minor_number + 1;
    for (int i = 0; i < DEVICES && slot < 0; i++) if (!devices[i]) slot = i;
    if (slot < 0) return -EBUSY;
    int key = pair(ends);
    if (key < 0) return -EIO;
    setsockopt(ends[1], IPPROTO_TCP, TCP_NODELAY, &one, sizeof one);
    setsockopt(ends[0], IPPROTO_TCP, TCP_USER_TIMEOUT, &mark, sizeof mark);
    setsockopt(ends[0], IPPROTO_TCP, TCP_KEEPIDLE, &minor, sizeof minor);
    setsockopt(ends[0], IPPROTO_TCP, TCP_KEEPINTVL, &number, sizeof number);
    setsockopt(ends[0], IPPROTO_TCP, TCP_KEEPCNT, &one, sizeof one);
    struct device *d = calloc(1, sizeof *d);
    if (!d) {
        close(ends[0]);
        close(ends[1]);
        return -ENOMEM;
    }
    d->key = key;
    d->stream = ends[1];
    d->waits = !(flags & O_NONBLOCK);
    d->codec = -1;
    d->priority = V4L2_PRIORITY_DEFAULT;
    d->colours[0] = V4L2_COLORSPACE_REC709;
    pthread_mutex_init(&d->lock, NULL);
    pthread_mutex_init(&d->feeding, NULL);
    pthread_mutex_init(&d->draining, NULL);
    pthread_cond_init(&d->changed, NULL);
    struct v4l2_format usual = {.type = V4L2_BUF_TYPE_VIDEO_OUTPUT_MPLANE};
    set_format(d, &usual, 1);
    devices[slot] = d;
    *give = ends[0];
    return 0;
}

static struct device *device_by(uint32_t key) {
    for (int i = 0; i < DEVICES; i++) if (devices[i] && devices[i]->key == (int) key) return devices[i];
    return NULL;
}

struct call {
    int sock, fd;
    struct device_ask ask;
    uint8_t body[DEVICE_ROOM];
};

static void reply(int sock, int result, const void *body, uint32_t size, int fd) {
    struct device_answer a = {result, size};
    struct iovec parts[2] = {{&a, sizeof a}, {(void *) body, size}};
    union {
        struct cmsghdr head;
        char room[CMSG_SPACE(sizeof(int))];
    } control;
    struct msghdr m = {.msg_iov = parts, .msg_iovlen = 2};
    if (fd >= 0) {
        m.msg_control = control.room;
        m.msg_controllen = sizeof control.room;
        struct cmsghdr *c = CMSG_FIRSTHDR(&m);
        *c = (struct cmsghdr) {.cmsg_level = SOL_SOCKET, .cmsg_type = SCM_RIGHTS, .cmsg_len = CMSG_LEN(sizeof fd)};
        memcpy(CMSG_DATA(c), &fd, sizeof fd);
    }
    sendmsg(sock, &m, MSG_NOSIGNAL);
}

static void *serve(void *arg) {
    struct call *c = arg;
    int give = -1, r = -ENODEV;
    uint32_t size = 0;
    pthread_mutex_lock(&devicesLock);
    if (c->ask.op == DEVICE_OPEN) {
        r = open_device(c->ask.offset, 10, &give);
        pthread_mutex_unlock(&devicesLock);
    } else {
        struct device *d = device_by(c->ask.key);
        if (d) pthread_mutex_lock(&d->lock);
        pthread_mutex_unlock(&devicesLock);
        if (d && c->ask.op == DEVICE_IOCTL && _IOC_SIZE(c->ask.command) <= c->ask.size) {
            size = c->ask.size;
            r = handle(d, c->ask.command, c->body, size, c->fd, &give);
        } else if (d && c->ask.op == DEVICE_MMAP) {
            uint32_t at = (uint32_t) c->ask.offset - DEVICE_MAP_FROM, index = (at & (CAPTURE_MAP - 1)) >> 16;
            struct queue *q = at >= CAPTURE_MAP ? &d->cap : &d->out;
            r = -EINVAL;
            if (index < (uint32_t) q->count && q->buffers[index].fd >= 0) {
                q->buffers[index].mapped = 1;
                give = fcntl(q->buffers[index].fd, F_DUPFD_CLOEXEC, 0);
                r = give < 0 ? -errno : 0;
            }
        }
        if (d) pthread_mutex_unlock(&d->lock);
    }
    reply(c->sock, r, c->body, size, give);
    if (give >= 0) close(give);
    if (c->fd >= 0) close(c->fd);
    close(c->sock);
    free(c);
    return NULL;
}

static int may_wait(const struct call *c) {
    if (c->ask.op != DEVICE_IOCTL) return 0;
    if (c->ask.command == VIDIOC_STREAMOFF || c->ask.command == VIDIOC_DECODER_CMD) return 1;
    struct device *d = c->ask.command == VIDIOC_DQBUF ? device_by(c->ask.key) : NULL;
    return d && d->waits;
}

static void take_call(int door) {
    int sock = accept4(door, NULL, NULL, SOCK_CLOEXEC);
    if (sock < 0) return;
    struct call *c = malloc(sizeof *c);
    if (!c) {
        close(sock);
        return;
    }
    c->sock = sock;
    c->fd = -1;
    struct iovec parts[2] = {{&c->ask, sizeof c->ask}, {c->body, sizeof c->body}};
    char control[CMSG_SPACE(sizeof(int) * DEVICE_PLANES)];
    struct msghdr m = {.msg_iov = parts, .msg_iovlen = 2, .msg_control = control, .msg_controllen = sizeof control};
    ssize_t n = recvmsg(sock, &m, MSG_CMSG_CLOEXEC);
    struct cmsghdr *h = n > 0 ? CMSG_FIRSTHDR(&m) : NULL;
    if (h && h->cmsg_type == SCM_RIGHTS) {
        int fds[DEVICE_PLANES], count = (int) ((h->cmsg_len - CMSG_LEN(0)) / sizeof(int));
        memcpy(fds, CMSG_DATA(h), sizeof(int) * (size_t) count);
        c->fd = fds[0];
        for (int i = 1; i < count; i++) close(fds[i]);
    }
    if (n < (ssize_t) sizeof c->ask || (size_t) n != sizeof c->ask + c->ask.size) {
        if (c->fd >= 0) close(c->fd);
        close(sock);
        free(c);
        return;
    }
    pthread_t t;
    if (may_wait(c) && pthread_create(&t, NULL, serve, c) == 0) pthread_detach(t);
    else serve(c);
}

static void *listen_on(void *arg) {
    int door = (int) (intptr_t) arg;
    for (;;) {
        struct pollfd all[DEVICES + 2] = {{.fd = door, .events = POLLIN}, {.fd = bell, .events = POLLIN}};
        struct device *of[DEVICES + 2] = {0};
        int n = 2;
        pthread_mutex_lock(&devicesLock);
        for (int i = 0; i < DEVICES; i++) if (devices[i]) {
            all[n] = (struct pollfd) {.fd = devices[i]->stream, .events = (short) (POLLRDHUP | (devices[i]->out.done.count ? POLLIN : 0))};
            of[n++] = devices[i];
        }
        pthread_mutex_unlock(&devicesLock);
        if (poll(all, (nfds_t) n, -1) < 0 && errno != EINTR) return NULL;
        uint64_t rings;
        if (all[1].revents && read(bell, &rings, sizeof rings) < 0) LOGW("bell: %s", strerror(errno));
        for (int i = 2; i < n; i++) if (all[i].revents) {
            if (!(all[i].revents & (POLLRDHUP | POLLHUP | POLLERR))) {
                input_free(of[i]);
                continue;
            }
            pthread_mutex_lock(&devicesLock);
            for (int k = 0; k < DEVICES; k++) if (devices[k] == of[i]) devices[k] = NULL;
            pthread_mutex_lock(&of[i]->lock);
            pthread_mutex_unlock(&of[i]->lock);
            pthread_mutex_unlock(&devicesLock);
            pthread_t t;
            if (pthread_create(&t, NULL, finish, of[i]) == 0) pthread_detach(t);
        }
        if (all[0].revents & POLLIN) take_call(door);
    }
}

int videodevice_listen(const char *path) {
    struct sockaddr_un at = {.sun_family = AF_UNIX};
    if (strlen(path) >= sizeof at.sun_path) return 0;
    strcpy(at.sun_path, path);
    unlink(path);
    int door = socket(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, 0);
    struct timespec number[2] = {{.tv_sec = MAJOR_VIDEO << 16 | 10}, {.tv_sec = MAJOR_VIDEO << 16 | 10}};
    pthread_t t;
    bell = eventfd(0, EFD_CLOEXEC | EFD_NONBLOCK);
    if (door < 0 || bind(door, (struct sockaddr *) &at, sizeof at) != 0 || chmod(path, 01700) != 0 || utimensat(AT_FDCWD, path, number, 0) != 0 || listen(door, 32) != 0 || pthread_create(&t, NULL, listen_on, (void *) (intptr_t) door) != 0) {
        LOGW("no video device: %s", strerror(errno));
        if (door >= 0) close(door);
        return 0;
    }
    pthread_detach(t);
    return 1;
}
