#include <android/log.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <poll.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/un.h>
#include <time.h>
#include <unistd.h>
#include <sound/asound.h>
#include "device_wire.h"

#define TAG "sounddevice"
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define FN(name) Java_dev_omalauncher_linux_SoundCard_##name
#define STREAMS 8
#define RING_FRAMES 65536u
#define RING_BYTES (RING_FRAMES * 8)
#define PAGE 16384u
#define TOKEN_ROOM 4096
#define CARD_NAME "Android"
#define COUNT(a) ((int) (sizeof(a) / sizeof(*(a))))
#define MASK(p) (p)->masks
#define RANGE(p, k) (&(p)->intervals[(k) - SNDRV_PCM_HW_PARAM_FIRST_INTERVAL])

enum { CONTROL, PLAYBACK, CAPTURE, KINDS };

struct stream {
    int used, kind, key, signal, served;
    int memory;
    uint8_t *ring;
    struct __snd_pcm_mmap_status64 *status;
    struct __snd_pcm_mmap_control64 *control;
    int format, channels, frame, rate;
    uint64_t period, buffer, boundary, start_at, stop_at, avail_min, base, delay;
    int tstamp_type;
    struct timespec trigger;
    pthread_cond_t changed;
};

static const struct { const char *name; int major, minor; } nodes[KINDS] = {{"controlC0", 116, 0}, {"pcmC0D0p", 116, 16}, {"pcmC0D0c", 116, 24}};
static const struct { int format, bytes; } formats[] = {{SNDRV_PCM_FORMAT_FLOAT_LE, 4}, {SNDRV_PCM_FORMAT_S32_LE, 4}, {SNDRV_PCM_FORMAT_S16_LE, 2}};
static struct stream streams[STREAMS];
static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t started = PTHREAD_COND_INITIALIZER;
static int listeners[KINDS];
static int bell = -1;

typedef struct snd_interval Range;

static Range exactly(unsigned v) { return (Range) {.min = v, .max = v, .integer = 1}; }
static Range between(unsigned lo, unsigned hi) { return (Range) {.min = lo, .max = hi, .integer = 1}; }

static int empty(const Range *r) { return r->empty || r->min > r->max || (r->min == r->max && (r->openmin || r->openmax)); }

static int narrow(Range *r, Range to) {
    Range was = *r;
    if (to.empty) r->empty = 1;
    if (to.min > r->min) r->min = to.min, r->openmin = to.openmin;
    else if (to.min == r->min && to.openmin) r->openmin = 1;
    if (to.max < r->max) r->max = to.max, r->openmax = to.openmax;
    else if (to.max == r->max && to.openmax) r->openmax = 1;
    if (to.integer || r->integer) {
        r->integer = 1;
        if (r->openmin) r->min++, r->openmin = 0;
        if (r->openmax) {
            if (r->max == 0) r->empty = 1;
            else r->max--;
            r->openmax = 0;
        }
    }
    if (empty(r)) return -EINVAL;
    return memcmp(&was, r, sizeof was) != 0;
}

static Range scaled_outwards(const Range *a, const Range *by, uint64_t times, const Range *over, uint64_t under) {
    uint64_t low = (uint64_t) a->min * (by ? by->min : 1) * times, high = (uint64_t) a->max * (by ? by->max : 1) * times;
    uint64_t low_by = under * (over ? over->max : 1), high_by = under * (over ? over->min : 1);
    Range r = {0};
    uint64_t lo = low_by ? low / low_by : 0, hi = high_by ? high / high_by : UINT32_MAX;
    r.openmin = (low_by && low % low_by != 0) || a->openmin || (by && by->openmin) || (over && over->openmax);
    r.openmax = (high_by && high % high_by != 0);
    if (r.openmax) hi++;
    r.openmax = r.openmax || a->openmax || (by && by->openmax) || (over && over->openmin);
    r.min = lo > UINT32_MAX ? UINT32_MAX : (unsigned) lo;
    r.max = hi > UINT32_MAX ? UINT32_MAX : (unsigned) hi;
    if (hi > UINT32_MAX) r.openmax = 0;
    return r;
}

static int keep(struct snd_mask *m, const int *allowed, int count) {
    uint32_t bits[2] = {0};
    for (int i = 0; i < count; i++) bits[allowed[i] / 32] |= 1u << allowed[i] % 32;
    uint32_t was[2] = {m->bits[0], m->bits[1]}, any = 0;
    for (int i = 0; i < COUNT(m->bits); i++) any |= m->bits[i] &= i < 2 ? bits[i] : 0;
    if (!any) return -EINVAL;
    return was[0] != m->bits[0] || was[1] != m->bits[1];
}

static int refine(int kind, struct snd_pcm_hw_params *p) {
    const int access[] = {SNDRV_PCM_ACCESS_MMAP_INTERLEAVED, SNDRV_PCM_ACCESS_RW_INTERLEAVED}, sub[] = {SNDRV_PCM_SUBFORMAT_STD};
    Range *bits = RANGE(p, SNDRV_PCM_HW_PARAM_SAMPLE_BITS), *frame = RANGE(p, SNDRV_PCM_HW_PARAM_FRAME_BITS);
    Range *channels = RANGE(p, SNDRV_PCM_HW_PARAM_CHANNELS), *rate = RANGE(p, SNDRV_PCM_HW_PARAM_RATE);
    Range *period_time = RANGE(p, SNDRV_PCM_HW_PARAM_PERIOD_TIME), *period = RANGE(p, SNDRV_PCM_HW_PARAM_PERIOD_SIZE);
    Range *period_bytes = RANGE(p, SNDRV_PCM_HW_PARAM_PERIOD_BYTES), *periods = RANGE(p, SNDRV_PCM_HW_PARAM_PERIODS);
    Range *buffer_time = RANGE(p, SNDRV_PCM_HW_PARAM_BUFFER_TIME), *buffer = RANGE(p, SNDRV_PCM_HW_PARAM_BUFFER_SIZE);
    Range *buffer_bytes = RANGE(p, SNDRV_PCM_HW_PARAM_BUFFER_BYTES);
    int r = 0, changed;
#define STEP(e) do { if ((r = (e)) < 0) return r; changed |= r; } while (0)
    do {
        changed = 0;
        int kept[COUNT(formats)], n = 0;
        for (int i = 0; i < COUNT(formats); i++) if ((unsigned) formats[i].bytes * 8 >= bits->min && (unsigned) formats[i].bytes * 8 <= bits->max) kept[n++] = formats[i].format;
        STEP(keep(&MASK(p)[0], access, 2));
        STEP(n ? keep(&MASK(p)[1], kept, n) : -EINVAL);
        STEP(keep(&MASK(p)[2], sub, 1));
        unsigned least = 64, most = 0;
        for (int i = 0; i < COUNT(formats); i++) {
            if (!(MASK(p)[1].bits[formats[i].format / 32] & 1u << formats[i].format % 32)) continue;
            unsigned b = (unsigned) formats[i].bytes * 8;
            if (b < least) least = b;
            if (b > most) most = b;
        }
        STEP(narrow(bits, between(least, most)));
        STEP(narrow(channels, kind == CAPTURE ? between(1, 2) : exactly(2)));
        STEP(narrow(rate, kind == CAPTURE ? exactly(48000) : between(rate->min > 44100 || (rate->min == 44100 && rate->openmin) ? 48000 : 44100, rate->max < 48000 || (rate->max == 48000 && rate->openmax) ? 44100 : 48000)));
        STEP(narrow(period, between(64, 8192)));
        STEP(narrow(periods, between(2, 64)));
        STEP(narrow(buffer, between(128, RING_FRAMES)));
        STEP(narrow(buffer_bytes, between(1, RING_BYTES)));
        STEP(narrow(frame, scaled_outwards(bits, channels, 1, NULL, 1)));
        STEP(narrow(bits, scaled_outwards(frame, NULL, 1, channels, 1)));
        STEP(narrow(channels, scaled_outwards(frame, NULL, 1, bits, 1)));
        STEP(narrow(period_bytes, scaled_outwards(period, frame, 1, NULL, 8)));
        STEP(narrow(period, scaled_outwards(period_bytes, NULL, 8, frame, 1)));
        STEP(narrow(frame, scaled_outwards(period_bytes, NULL, 8, period, 1)));
        STEP(narrow(buffer_bytes, scaled_outwards(buffer, frame, 1, NULL, 8)));
        STEP(narrow(buffer, scaled_outwards(buffer_bytes, NULL, 8, frame, 1)));
        STEP(narrow(buffer, scaled_outwards(period, periods, 1, NULL, 1)));
        STEP(narrow(periods, scaled_outwards(buffer, NULL, 1, period, 1)));
        STEP(narrow(period, scaled_outwards(buffer, NULL, 1, periods, 1)));
        STEP(narrow(period_time, scaled_outwards(period, NULL, 1000000, rate, 1)));
        STEP(narrow(period, scaled_outwards(period_time, rate, 1, NULL, 1000000)));
        STEP(narrow(buffer_time, scaled_outwards(buffer, NULL, 1000000, rate, 1)));
        STEP(narrow(buffer, scaled_outwards(buffer_time, rate, 1, NULL, 1000000)));
    } while (changed);
#undef STEP
    p->cmask = p->rmask;
    p->info = SNDRV_PCM_INFO_MMAP | SNDRV_PCM_INFO_MMAP_VALID | SNDRV_PCM_INFO_INTERLEAVED | SNDRV_PCM_INFO_BLOCK_TRANSFER | SNDRV_PCM_INFO_PAUSE;
    p->msbits = bits->min == bits->max ? bits->min : 0;
    p->rate_num = rate->min == rate->max ? rate->min : 0;
    p->rate_den = p->rate_num ? 1 : 0;
    p->fifo_size = 0;
    return 0;
}

static int choose(int kind, struct snd_pcm_hw_params *p) {
    int r = refine(kind, p);
    for (int m = 0; m < 3 && r == 0; m++) {
        int first = 0;
        while (!(p->masks[m].bits[first / 32] & 1u << first % 32)) first++;
        memset(&p->masks[m], 0, sizeof p->masks[m]);
        p->masks[m].bits[first / 32] = 1u << first % 32;
        r = refine(kind, p);
    }
    static const struct { int what, last; } order[] = {
        {SNDRV_PCM_HW_PARAM_CHANNELS, 0}, {SNDRV_PCM_HW_PARAM_RATE, 1}, {SNDRV_PCM_HW_PARAM_PERIOD_SIZE, 0}, {SNDRV_PCM_HW_PARAM_BUFFER_SIZE, 1},
    };
    for (int i = 0; i < COUNT(order) && r == 0; i++) {
        Range *v = RANGE(p, order[i].what);
        unsigned pick = order[i].last ? v->max : v->min;
        *v = exactly(pick);
        r = refine(kind, p);
    }
    return r;
}

static uint64_t frames_ahead(const struct stream *s) {
    uint64_t hw = s->status->hw_ptr, app = atomic_load_explicit((_Atomic uint64_t *) &s->control->appl_ptr, memory_order_acquire);
    int64_t n = s->kind == PLAYBACK ? (int64_t) (app - hw) : (int64_t) (hw - app);
    if (n < -(int64_t) (s->boundary / 2)) n += (int64_t) s->boundary;
    else if (n > (int64_t) (s->boundary / 2)) n -= (int64_t) s->boundary;
    return (uint64_t) n;
}

static int64_t available(const struct stream *s) {
    int64_t ahead = (int64_t) frames_ahead(s);
    return s->kind == PLAYBACK ? (int64_t) s->buffer - ahead : ahead;
}

static void set_state(struct stream *s, int state) {
    atomic_store_explicit((_Atomic int *) &s->status->state, state, memory_order_release);
    pthread_cond_broadcast(&s->changed);
    pthread_cond_broadcast(&started);
}

static int state_of(const struct stream *s) { return (int) s->status->state; }

static int active(const struct stream *s) { return state_of(s) == SNDRV_PCM_STATE_RUNNING || state_of(s) == SNDRV_PCM_STATE_DRAINING; }

static void stamp(const struct stream *s, struct timespec *t) { clock_gettime(s->tstamp_type == SNDRV_PCM_TSTAMP_TYPE_MONOTONIC ? CLOCK_MONOTONIC : s->tstamp_type == SNDRV_PCM_TSTAMP_TYPE_MONOTONIC_RAW ? CLOCK_MONOTONIC_RAW : CLOCK_REALTIME, t); }

static void give_readiness(struct stream *s) {
    int state = state_of(s);
    int ready = state == SNDRV_PCM_STATE_XRUN || state == SNDRV_PCM_STATE_SETUP || state == SNDRV_PCM_STATE_DISCONNECTED ||
                (s->buffer && state != SNDRV_PCM_STATE_DRAINING && available(s) >= (int64_t) (s->control->avail_min ? s->control->avail_min : 1));
    char token[8];
    if (!ready) return;
    if (s->kind == PLAYBACK) while (read(s->signal, token, sizeof token) > 0) {}
    else if (write(s->signal, "x", 1) < 0 && errno != EAGAIN) LOGW("signal: %s", strerror(errno));
}

static void reset_pointers(struct stream *s) {
    s->status->hw_ptr = 0;
    s->control->appl_ptr = 0;
    s->base = 0;
    s->delay = 0;
}

static void advance(struct stream *s, uint64_t frames) {
    uint64_t hw = s->status->hw_ptr + frames;
    if (hw >= s->boundary) hw -= s->boundary;
    struct timespec now;
    stamp(s, &now);
    s->status->tstamp.tv_sec = now.tv_sec;
    s->status->tstamp.tv_nsec = now.tv_nsec;
    atomic_store_explicit((_Atomic uint64_t *) &s->status->hw_ptr, hw, memory_order_release);
}

static int begin(struct stream *s) {
    if (state_of(s) != SNDRV_PCM_STATE_PREPARED) return -EBADFD;
    if (s->kind == PLAYBACK && frames_ahead(s) == 0) return -EPIPE;
    stamp(s, &s->trigger);
    set_state(s, SNDRV_PCM_STATE_RUNNING);
    return 0;
}

static void release(struct stream *s) {
    set_state(s, SNDRV_PCM_STATE_DISCONNECTED);
    while (s->served) pthread_cond_wait(&s->changed, &lock);
    close(s->signal);
    if (s->ring) munmap(s->ring, RING_BYTES + 2 * PAGE);
    close(s->memory);
    pthread_cond_destroy(&s->changed);
    memset(s, 0, sizeof *s);
}

static int inode(int fd) {
    struct stat st;
    return fstat(fd, &st) == 0 ? (int) (st.st_ino & 0x7fffffff) : -1;
}

static int open_stream(int kind, int *given) {
    struct stream *s = NULL;
    for (int i = 0; i < STREAMS && !s; i++) if (!streams[i].used) s = &streams[i];
    if (!s) return -EBUSY;
    int ends[2];
    if (pipe2(ends, O_CLOEXEC | O_NONBLOCK) != 0) return -errno;
    int theirs = kind == PLAYBACK ? ends[1] : ends[0], mine = kind == PLAYBACK ? ends[0] : ends[1];
    fcntl(theirs, F_SETPIPE_SZ, TOKEN_ROOM);
    if (kind == PLAYBACK && write(theirs, "x", 1) != 1) LOGW("the pipe took nothing");
    fcntl(theirs, F_SETFL, fcntl(theirs, F_GETFL) & ~O_NONBLOCK);
    fcntl(theirs, F_SETSIG, SOUND_MARK + kind);
    *s = (struct stream) {.used = 1, .kind = kind, .signal = mine, .memory = -1};
    pthread_cond_init(&s->changed, NULL);
    s->key = inode(theirs);
    s->memory = (int) syscall(__NR_memfd_create, "sound", 1u);
    int size = RING_BYTES + 2 * PAGE;
    if (s->memory >= 0 && ftruncate(s->memory, size) == 0) s->ring = mmap(NULL, (size_t) size, PROT_READ | PROT_WRITE, MAP_SHARED, s->memory, 0);
    if (s->ring == MAP_FAILED || !s->ring) {
        s->ring = NULL;
        close(theirs);
        s->status = calloc(1, sizeof *s->status);
        release(s);
        return -ENOMEM;
    }
    s->status = (void *) (s->ring + RING_BYTES);
    s->control = (void *) (s->ring + RING_BYTES + PAGE);
    s->tstamp_type = SNDRV_PCM_TSTAMP_TYPE_GETTIMEOFDAY;
    *given = theirs;
    uint64_t one = 1;
    if (write(bell, &one, sizeof one) < 0) LOGW("bell: %s", strerror(errno));
    return 0;
}

static struct stream *find(int key) {
    for (int i = 0; i < STREAMS; i++) if (streams[i].used && streams[i].key == key) return &streams[i];
    return NULL;
}

static void describe(int kind, struct snd_pcm_info *info) {
    int busy = 0;
    for (int i = 0; i < STREAMS; i++) busy += streams[i].used && streams[i].kind == kind;
    memset(info, 0, sizeof *info);
    info->stream = kind == CAPTURE ? SNDRV_PCM_STREAM_CAPTURE : SNDRV_PCM_STREAM_PLAYBACK;
    strcpy((char *) info->id, CARD_NAME);
    strcpy((char *) info->name, CARD_NAME);
    strcpy((char *) info->subname, "subdevice #0");
    info->subdevices_count = STREAMS;
    info->subdevices_avail = (unsigned) (STREAMS - busy);
}

static void fill_status(struct stream *s, struct snd_pcm_status *st) {
    memset(st, 0, sizeof *st);
    struct timespec now;
    stamp(s, &now);
    st->state = (int) state_of(s);
    memcpy(&st->trigger_tstamp, &s->trigger, sizeof s->trigger);
    memcpy(&st->tstamp, &now, sizeof now);
    if (!s->buffer) return;
    st->appl_ptr = s->control->appl_ptr;
    st->hw_ptr = s->status->hw_ptr;
    st->avail = (unsigned long) (available(s) < 0 ? 0 : available(s));
    st->avail_max = st->avail;
    st->delay = (long) ((int64_t) frames_ahead(s) + (active(s) ? (int64_t) s->delay : 0));
}

static int set_hardware(struct stream *s, struct snd_pcm_hw_params *p) {
    if (active(s)) return -EBADFD;
    int r = choose(s->kind, p);
    if (r < 0) return r;
    for (int i = 0; i < COUNT(formats); i++) if (MASK(p)[1].bits[formats[i].format / 32] & 1u << formats[i].format % 32) s->format = formats[i].format, s->frame = formats[i].bytes;
    s->channels = (int) RANGE(p, SNDRV_PCM_HW_PARAM_CHANNELS)->min;
    s->rate = (int) RANGE(p, SNDRV_PCM_HW_PARAM_RATE)->min;
    s->frame *= s->channels;
    s->period = RANGE(p, SNDRV_PCM_HW_PARAM_PERIOD_SIZE)->min;
    s->buffer = RANGE(p, SNDRV_PCM_HW_PARAM_BUFFER_SIZE)->min;
    s->boundary = s->buffer;
    while (s->boundary * 2 <= (uint64_t) INT64_MAX - s->buffer) s->boundary *= 2;
    s->control->avail_min = s->period;
    s->start_at = 1;
    s->stop_at = s->buffer;
    memset(s->ring, 0, RING_BYTES);
    reset_pointers(s);
    set_state(s, SNDRV_PCM_STATE_SETUP);
    LOGI("%s: %d Hz, %d channels, format %d, period %d of %d frames", s->kind == PLAYBACK ? "playback" : "capture", s->rate, s->channels, s->format, (int) s->period, (int) s->buffer);
    return 0;
}

static int set_software(struct stream *s, struct snd_pcm_sw_params *p) {
    if (!s->buffer) return -EBADFD;
    if (p->avail_min == 0) return -EINVAL;
    p->boundary = s->boundary;
    s->control->avail_min = p->avail_min;
    s->start_at = p->start_threshold;
    s->stop_at = p->stop_threshold;
    if (p->proto >= SNDRV_PROTOCOL_VERSION(2, 0, 12)) s->tstamp_type = (int) p->tstamp_type;
    return 0;
}

static int sync_pointers(struct stream *s, struct snd_pcm_sync_ptr *p) {
    if (!(p->flags & SNDRV_PCM_SYNC_PTR_APPL)) s->control->appl_ptr = p->c.control.appl_ptr;
    else p->c.control.appl_ptr = s->control->appl_ptr;
    if (!(p->flags & SNDRV_PCM_SYNC_PTR_AVAIL_MIN)) s->control->avail_min = p->c.control.avail_min;
    else p->c.control.avail_min = s->control->avail_min;
    p->s.status.state = (int) state_of(s);
    p->s.status.hw_ptr = s->status->hw_ptr;
    memcpy(&p->s.status.tstamp, (void *) &s->status->tstamp, sizeof p->s.status.tstamp);
    p->s.status.suspended_state = 0;
    return 0;
}

static void move_ring(struct stream *s, uint64_t at, uint8_t *data, uint64_t frames, int out) {
    while (frames) {
        uint64_t from = at % s->buffer, n = s->buffer - from < frames ? s->buffer - from : frames;
        uint8_t *ring = s->ring + from * (uint64_t) s->frame;
        if (out) memcpy(data, ring, n * (uint64_t) s->frame);
        else memcpy(ring, data, n * (uint64_t) s->frame);
        data += n * (uint64_t) s->frame;
        at += n;
        frames -= n;
    }
}

static int transfer(struct stream *s, uint8_t *data, uint32_t size, uint32_t *back, int out) {
    int state = state_of(s);
    if (state == SNDRV_PCM_STATE_XRUN) return -EPIPE;
    if (!s->buffer || state == SNDRV_PCM_STATE_OPEN || state == SNDRV_PCM_STATE_SETUP) return -EBADFD;
    if (out && state == SNDRV_PCM_STATE_PREPARED) begin(s);
    int64_t room = available(s), wanted = (int64_t) size / s->frame;
    int64_t n = wanted < room ? wanted : room;
    if (n <= 0) return -EAGAIN;
    uint64_t app = s->control->appl_ptr;
    move_ring(s, app, data, (uint64_t) n, out);
    s->control->appl_ptr = (app + (uint64_t) n) % s->boundary;
    if (!out && state == SNDRV_PCM_STATE_PREPARED && frames_ahead(s) >= s->start_at) begin(s);
    if (out) *back = (uint32_t) n * (uint32_t) s->frame;
    return (int) n;
}

static int stream_call(struct stream *s, uint32_t command, uint8_t *body, uint32_t size, uint32_t *back) {
    *back = size;
    uint64_t frames;
    int state = state_of(s);
    switch (command & 0xff) {
    case 0x00: *(int *) body = SNDRV_PCM_VERSION; return 0;
    case 0x01: describe(s->kind, (void *) body); return 0;
    case 0x02: case 0x04: return 0;
    case 0x03: s->tstamp_type = *(int *) body; return 0;
    case 0x10: return size == sizeof(struct snd_pcm_hw_params) ? refine(s->kind, (void *) body) : -EINVAL;
    case 0x11: return size == sizeof(struct snd_pcm_hw_params) ? set_hardware(s, (void *) body) : -EINVAL;
    case 0x12:
        if (active(s)) return -EBADFD;
        set_state(s, SNDRV_PCM_STATE_OPEN);
        s->buffer = 0;
        return 0;
    case 0x13: return size == sizeof(struct snd_pcm_sw_params) ? set_software(s, (void *) body) : -EINVAL;
    case 0x20: case 0x24: fill_status(s, (void *) body); return 0;
    case 0x21: {
        if (state == SNDRV_PCM_STATE_XRUN) return -EPIPE;
        if (!s->buffer) return -EBADFD;
        *(long *) body = (long) ((int64_t) frames_ahead(s) + (active(s) ? (int64_t) s->delay : 0));
        return 0;
    }
    case 0x22: return state == SNDRV_PCM_STATE_XRUN ? -EPIPE : s->buffer ? 0 : -EBADFD;
    case 0x23: return size == sizeof(struct snd_pcm_sync_ptr) ? sync_pointers(s, (void *) body) : -EINVAL;
    case 0x32: {
        struct snd_pcm_channel_info *c = (void *) body;
        if (!s->buffer || c->channel >= (unsigned) s->channels) return -EINVAL;
        c->offset = (long) DEVICE_MAP_FROM;
        c->first = c->channel * (unsigned) (s->frame / s->channels) * 8;
        c->step = (unsigned) s->frame * 8;
        return 0;
    }
    case 0x40:
        if (!s->buffer || active(s)) return s->buffer ? -EBUSY : -EBADFD;
        reset_pointers(s);
        set_state(s, SNDRV_PCM_STATE_PREPARED);
        return 0;
    case 0x41: s->control->appl_ptr = s->status->hw_ptr; return 0;
    case 0x42: return begin(s);
    case 0x43:
        if (!s->buffer) return -EBADFD;
        set_state(s, SNDRV_PCM_STATE_SETUP);
        return 0;
    case 0x44:
        if (!s->buffer) return -EBADFD;
        if (state == SNDRV_PCM_STATE_XRUN) return -EPIPE;
        if (s->kind == PLAYBACK && state == SNDRV_PCM_STATE_PREPARED && frames_ahead(s)) begin(s);
        if (s->kind == PLAYBACK && active(s) && frames_ahead(s)) {
            if (state_of(s) == SNDRV_PCM_STATE_RUNNING) set_state(s, SNDRV_PCM_STATE_DRAINING);
            return -EAGAIN;
        }
        set_state(s, SNDRV_PCM_STATE_SETUP);
        return 0;
    case 0x45:
        if (*(int *) body && state == SNDRV_PCM_STATE_RUNNING) set_state(s, SNDRV_PCM_STATE_PAUSED);
        else if (!*(int *) body && state == SNDRV_PCM_STATE_PAUSED) set_state(s, SNDRV_PCM_STATE_RUNNING);
        else return -EBADFD;
        return 0;
    case 0x46: {
        frames = *(uint64_t *) body;
        uint64_t most = s->kind == PLAYBACK ? ((int64_t) frames_ahead(s) > 0 ? frames_ahead(s) : 0) : s->buffer - frames_ahead(s);
        if (frames > most) frames = most;
        s->control->appl_ptr = (s->control->appl_ptr + s->boundary - frames) % s->boundary;
        *(uint64_t *) body = frames;
        return (int) frames;
    }
    case 0x49: {
        frames = *(uint64_t *) body;
        int64_t room = available(s);
        if ((int64_t) frames > room) frames = room > 0 ? (uint64_t) room : 0;
        s->control->appl_ptr = (s->control->appl_ptr + frames) % s->boundary;
        *(uint64_t *) body = frames;
        return (int) frames;
    }
    case 0x47: return -ENOSYS;
    case 0x48: set_state(s, SNDRV_PCM_STATE_XRUN); return 0;
    case 0x50: *back = 0; return transfer(s, body, size, back, 0);
    case 0x51: *back = 0; return transfer(s, body, size, back, 1);
    default: return -ENOTTY;
    }
}

static int control_call(uint32_t command, uint8_t *body, uint32_t size, uint32_t *back) {
    *back = size;
    switch (command & 0xff) {
    case 0x00: *(int *) body = SNDRV_CTL_VERSION; return 0;
    case 0x01: {
        struct snd_ctl_card_info *c = (void *) body;
        memset(c, 0, sizeof *c);
        strcpy((char *) c->id, CARD_NAME);
        strcpy((char *) c->driver, CARD_NAME);
        strcpy((char *) c->name, CARD_NAME);
        strcpy((char *) c->longname, "Sound through Android");
        return 0;
    }
    case 0x10: {
        struct snd_ctl_elem_list *l = (void *) body;
        l->used = l->count = 0;
        return 0;
    }
    case 0x16: return 0;
    case 0x30: *(int *) body = *(int *) body < 0 ? 0 : -1; return 0;
    case 0x31: {
        struct snd_pcm_info *i = (void *) body;
        int kind = i->stream == SNDRV_PCM_STREAM_CAPTURE ? CAPTURE : PLAYBACK;
        if (i->device != 0) return -ENOENT;
        describe(kind, i);
        return 0;
    }
    case 0x20: case 0x40: case 0x43: *(int *) body = -1; return 0;
    case 0x32: case 0x42: return 0;
    case 0xd1: *(int *) body = 0; return 0;
    default: return -ENOTTY;
    }
}

static int open_control(int *given) {
    int ends[2];
    if (pipe2(ends, O_CLOEXEC) != 0) return -errno;
    fcntl(ends[0], F_SETSIG, SOUND_MARK + CONTROL);
    static int quiet[64], next;
    if (quiet[next]) close(quiet[next]);
    quiet[next] = ends[1];
    next = (next + 1) % 64;
    *given = ends[0];
    return 0;
}

static void answer(int client, int kind) {
    _Alignas(16) uint8_t body[DEVICE_ROOM];
    struct device_ask ask;
    struct iovec in[2] = {{&ask, sizeof ask}, {body, sizeof body}};
    struct msghdr m = {.msg_iov = in, .msg_iovlen = 2};
    ssize_t n = recvmsg(client, &m, MSG_CMSG_CLOEXEC);
    if (n < (ssize_t) sizeof ask) return;
    uint32_t size = (uint32_t) (n - (ssize_t) sizeof ask), back = 0;
    int given = -1, owned = 0, result = -EINVAL;
    pthread_mutex_lock(&lock);
    struct stream *s = find((int) ask.key);
    if (ask.op == DEVICE_OPEN) {
        result = kind == CONTROL ? open_control(&given) : open_stream(kind, &given);
        owned = 1;
    } else if (ask.op == DEVICE_IOCTL && kind == CONTROL) {
        result = control_call(ask.command, body, size, &back);
    } else if (ask.op == DEVICE_IOCTL && s) {
        result = stream_call(s, ask.command, body, size, &back);
        if (state_of(s) != SNDRV_PCM_STATE_OPEN) give_readiness(s);
    } else if (ask.op == DEVICE_FRAME && s) {
        result = s->buffer ? s->frame : -EBADFD;
    } else if (ask.op == DEVICE_MMAP && s) {
        uint32_t offset = (uint32_t) ask.offset;
        int part = offset >= DEVICE_MAP_FROM ? 0 : offset == SNDRV_PCM_MMAP_OFFSET_STATUS_NEW || offset == SNDRV_PCM_MMAP_OFFSET_STATUS_OLD ? 1 : offset == SNDRV_PCM_MMAP_OFFSET_CONTROL_NEW || offset == SNDRV_PCM_MMAP_OFFSET_CONTROL_OLD ? 2 : -1;
        if (part >= 0) given = s->memory, result = part == 0 ? 0 : (int) (RING_BYTES + (unsigned) (part - 1) * PAGE);
    }
    struct device_answer reply = {result, back};
    struct iovec out[2] = {{&reply, sizeof reply}, {body, back}};
    union {
        struct cmsghdr head;
        char room[CMSG_SPACE(sizeof(int))];
    } carried = {0};
    struct msghdr r = {.msg_iov = out, .msg_iovlen = 2};
    if (given >= 0) {
        r.msg_control = &carried;
        r.msg_controllen = sizeof carried;
        carried.head = (struct cmsghdr) {.cmsg_len = CMSG_LEN(sizeof(int)), .cmsg_level = SOL_SOCKET, .cmsg_type = SCM_RIGHTS};
        memcpy(CMSG_DATA(&carried.head), &given, sizeof given);
    }
    sendmsg(client, &r, MSG_NOSIGNAL);
    if (owned && given >= 0) close(given);
    pthread_mutex_unlock(&lock);
}

static void *serve(void *unused) {
    while (1) {
        struct pollfd p[KINDS + 1 + STREAMS];
        struct stream *of[STREAMS];
        int n = 0;
        for (; n < KINDS; n++) p[n] = (struct pollfd) {.fd = listeners[n], .events = POLLIN};
        p[n++] = (struct pollfd) {.fd = bell, .events = POLLIN};
        pthread_mutex_lock(&lock);
        for (int i = 0; i < STREAMS; i++) {
            if (!streams[i].used) continue;
            of[n - KINDS - 1] = &streams[i];
            p[n++] = (struct pollfd) {.fd = streams[i].signal, .events = 0};
        }
        pthread_mutex_unlock(&lock);
        if (poll(p, (nfds_t) n, -1) < 0) continue;
        if (p[KINDS].revents) {
            uint64_t rung;
            if (read(bell, &rung, sizeof rung) < 0) LOGW("bell: %s", strerror(errno));
        }
        for (int i = KINDS + 1; i < n; i++) {
            if (!(p[i].revents & (POLLHUP | POLLERR))) continue;
            pthread_mutex_lock(&lock);
            release(of[i - KINDS - 1]);
            pthread_mutex_unlock(&lock);
        }
        for (int k = 0; k < KINDS; k++) {
            if (!(p[k].revents & POLLIN)) continue;
            int client = accept4(listeners[k], NULL, NULL, SOCK_CLOEXEC);
            if (client < 0) continue;
            answer(client, k);
            close(client);
        }
    }
    return unused;
}

static int bind_node(const char *dir, int kind) {
    struct sockaddr_un at = {.sun_family = AF_UNIX};
    if (snprintf(at.sun_path, sizeof at.sun_path, "%s/%s", dir, nodes[kind].name) >= (int) sizeof at.sun_path) return -1;
    unlink(at.sun_path);
    int s = socket(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, 0);
    if (s < 0 || bind(s, (struct sockaddr *) &at, sizeof at) != 0 || listen(s, 64) != 0 || chmod(at.sun_path, S_ISVTX | 0600) != 0) return -1;
    struct timespec number[2] = {{.tv_sec = nodes[kind].major << 16 | nodes[kind].minor}, {.tv_sec = nodes[kind].major << 16 | nodes[kind].minor}};
    utimensat(AT_FDCWD, at.sun_path, number, 0);
    return s;
}

JNIEXPORT jboolean JNICALL FN(listen)(JNIEnv *env, jclass cls, jstring jdir) {
    const char *dir = (*env)->GetStringUTFChars(env, jdir, NULL);
    int ok = 1;
    for (int k = 0; k < KINDS && ok; k++) ok = (listeners[k] = bind_node(dir, k)) >= 0;
    (*env)->ReleaseStringUTFChars(env, jdir, dir);
    if (!ok) return JNI_FALSE;
    bell = (int) syscall(__NR_eventfd2, 0, O_CLOEXEC | O_NONBLOCK);
    pthread_t t;
    return pthread_create(&t, NULL, serve, NULL) == 0;
}

JNIEXPORT jlong JNICALL FN(nextPlayback)(JNIEnv *env, jclass cls) {
    pthread_mutex_lock(&lock);
    while (1) {
        for (int i = 0; i < STREAMS; i++) {
            struct stream *s = &streams[i];
            if (!s->used || s->kind != PLAYBACK || s->served || !active(s)) continue;
            s->served = 1;
            pthread_mutex_unlock(&lock);
            return (jlong) (intptr_t) s;
        }
        pthread_cond_wait(&started, &lock);
    }
}

JNIEXPORT jint JNICALL FN(rate)(JNIEnv *env, jclass cls, jlong stream) { return ((struct stream *) (intptr_t) stream)->rate; }

JNIEXPORT jint JNICALL FN(period)(JNIEnv *env, jclass cls, jlong stream) { return (jint) ((struct stream *) (intptr_t) stream)->period; }

static void to_float(const struct stream *s, const uint8_t *from, float *to, uint64_t frames) {
    uint64_t n = frames * 2;
    if (s->format == SNDRV_PCM_FORMAT_FLOAT_LE) memcpy(to, from, n * 4);
    else if (s->format == SNDRV_PCM_FORMAT_S32_LE) for (uint64_t i = 0; i < n; i++) to[i] = (float) ((const int32_t *) from)[i] / 2147483648.0f;
    else for (uint64_t i = 0; i < n; i++) to[i] = (float) ((const int16_t *) from)[i] / 32768.0f;
}

JNIEXPORT jint JNICALL FN(pull)(JNIEnv *env, jclass cls, jlong stream, jobject jbuffer, jint wanted, jint delay) {
    struct stream *s = (struct stream *) (intptr_t) stream;
    float *out = (*env)->GetDirectBufferAddress(env, jbuffer);
    uint8_t raw[8192];
    pthread_mutex_lock(&lock);
    if (!active(s)) {
        pthread_mutex_unlock(&lock);
        return 0;
    }
    s->delay = (uint64_t) (delay > 0 ? delay : 0);
    uint64_t frames = (uint64_t) wanted, done = 0;
    int64_t ahead = (int64_t) frames_ahead(s);
    uint64_t have = ahead <= 0 ? 0 : (uint64_t) ahead < frames ? (uint64_t) ahead : frames;
    uint64_t hw = s->status->hw_ptr;
    while (done < have) {
        uint64_t n = have - done, most = sizeof raw / (unsigned) s->frame;
        if (n > most) n = most;
        move_ring(s, hw + done, raw, n, 1);
        to_float(s, raw, out + done * 2, n);
        done += n;
    }
    int draining = state_of(s) == SNDRV_PCM_STATE_DRAINING;
    if (have < frames) {
        memset(out + have * 2, 0, (frames - have) * 8);
        if (draining || s->stop_at <= s->buffer) {
            advance(s, have);
            set_state(s, draining ? SNDRV_PCM_STATE_SETUP : SNDRV_PCM_STATE_XRUN);
            give_readiness(s);
            pthread_mutex_unlock(&lock);
            return (jint) frames;
        }
    }
    advance(s, frames);
    give_readiness(s);
    pthread_mutex_unlock(&lock);
    return (jint) frames;
}

JNIEXPORT jboolean JNICALL FN(resumed)(JNIEnv *env, jclass cls, jlong stream, jint millis) {
    struct stream *s = (struct stream *) (intptr_t) stream;
    struct timespec until;
    clock_gettime(CLOCK_REALTIME, &until);
    until.tv_sec += millis / 1000;
    until.tv_nsec += millis % 1000 * 1000000L;
    if (until.tv_nsec >= 1000000000L) until.tv_sec++, until.tv_nsec -= 1000000000L;
    pthread_mutex_lock(&lock);
    int r = 0;
    while (!active(s) && state_of(s) != SNDRV_PCM_STATE_DISCONNECTED && r == 0) r = pthread_cond_timedwait(&s->changed, &lock, &until);
    int on = active(s);
    pthread_mutex_unlock(&lock);
    return on;
}

JNIEXPORT void JNICALL FN(leave)(JNIEnv *env, jclass cls, jlong stream) {
    struct stream *s = (struct stream *) (intptr_t) stream;
    pthread_mutex_lock(&lock);
    s->served = 0;
    pthread_cond_broadcast(&s->changed);
    pthread_mutex_unlock(&lock);
}

static int recording(void) {
    for (int i = 0; i < STREAMS; i++) if (streams[i].used && streams[i].kind == CAPTURE && active(&streams[i])) return 1;
    return 0;
}

JNIEXPORT jboolean JNICALL FN(recordingChanged)(JNIEnv *env, jclass cls, jboolean was) {
    pthread_mutex_lock(&lock);
    while (recording() == (was != 0)) pthread_cond_wait(&started, &lock);
    int now = recording();
    pthread_mutex_unlock(&lock);
    return now;
}

JNIEXPORT void JNICALL FN(push)(JNIEnv *env, jclass cls, jbyteArray jbytes, jint size) {
    int16_t heard[4096];
    for (int at = 0; at + 1 < size;) {
        int n = size - at < (int) sizeof heard ? (size - at) / 2 : COUNT(heard);
        (*env)->GetByteArrayRegion(env, jbytes, at, n * 2, (jbyte *) heard);
        at += n * 2;
        pthread_mutex_lock(&lock);
        for (int i = 0; i < STREAMS; i++) {
            struct stream *s = &streams[i];
            if (!s->used || s->kind != CAPTURE || state_of(s) != SNDRV_PCM_STATE_RUNNING) continue;
            uint64_t hw = s->status->hw_ptr;
            for (int f = 0; f < n; f++) {
                uint8_t *to = s->ring + (hw + (uint64_t) f) % s->buffer * (uint64_t) s->frame;
                for (int c = 0; c < s->channels; c++) {
                    if (s->format == SNDRV_PCM_FORMAT_S16_LE) ((int16_t *) to)[c] = heard[f];
                    else if (s->format == SNDRV_PCM_FORMAT_S32_LE) ((int32_t *) to)[c] = (int32_t) heard[f] * 65536;
                    else ((float *) to)[c] = (float) heard[f] / 32768.0f;
                }
            }
            advance(s, (uint64_t) n);
            if (available(s) > (int64_t) s->buffer && s->stop_at <= s->buffer) set_state(s, SNDRV_PCM_STATE_XRUN);
            give_readiness(s);
        }
        pthread_mutex_unlock(&lock);
    }
}
