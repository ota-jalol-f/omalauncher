#include <libavcodec/avcodec.h>
#include <libavutil/pixdesc.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>
#include "../src/wire.h"

struct surface {
    struct wire_surface about;
    uint8_t *map;
};

static int read_all(int sock, void *into, size_t n, int *fd) {
    char *at = into;
    while (n) {
        char room[CMSG_SPACE(sizeof(int))];
        struct iovec part = {at, n};
        struct msghdr m = {.msg_iov = &part, .msg_iovlen = 1, .msg_control = room, .msg_controllen = sizeof room};
        ssize_t got = recvmsg(sock, &m, 0);
        if (got <= 0) return 0;
        struct cmsghdr *c = CMSG_FIRSTHDR(&m);
        if (c && fd) memcpy(fd, CMSG_DATA(c), sizeof *fd);
        at += got;
        n -= (size_t) got;
    }
    return 1;
}

static void done(int sock, uint64_t seq, uint32_t surface, uint32_t ok) {
    struct { struct wire_head head; struct wire_done done; } m = {{WIRE_DONE, sizeof m.done}, {seq, surface, ok}};
    if (write(sock, &m, sizeof m) != sizeof m) return;
}

static void *serve(void *arg) {
    int sock = (int) (intptr_t) arg;
    struct wire_head head;
    struct wire_open open;
    static const enum AVCodecID ids[] = {AV_CODEC_ID_H264, AV_CODEC_ID_HEVC, AV_CODEC_ID_VP9, AV_CODEC_ID_AV1, AV_CODEC_ID_VP8};
    if (!read_all(sock, &head, sizeof head, NULL) || !read_all(sock, &open, sizeof open, NULL)) return NULL;
    struct { struct wire_head head; struct wire_opened opened; } hello = {{WIRE_OPEN, sizeof hello.opened}, {1, 31, getenv("DUMP") != NULL}};
    write(sock, &hello, sizeof hello);
    if (open.codec >= CODECS) goto out;
    const AVCodec *codec = open.codec == CODEC_AV1 ? avcodec_find_decoder_by_name("libdav1d") : avcodec_find_decoder(ids[open.codec]);
    AVCodecContext *c = avcodec_alloc_context3(codec);
    c->flags |= AV_CODEC_FLAG_LOW_DELAY | AV_CODEC_FLAG_COPY_OPAQUE;
    c->thread_count = 1;
    int planar = 0;
    if (avcodec_open2(c, codec, NULL)) goto out;
    AVFrame *f = av_frame_alloc();
    AVPacket *p = av_packet_alloc();
    struct surface surfaces[256] = {0};
    uint32_t of_seq[1 << 16] = {0};
    long in = 0, shown = 0;
    int fd = -1;
    while (read_all(sock, &head, sizeof head, &fd)) {
        if (head.type == WIRE_SURFACE) {
            struct wire_surface about;
            read_all(sock, &about, sizeof about, NULL);
            struct surface *s = &surfaces[about.id & 255];
            s->about = about;
            s->map = mmap(NULL, about.size, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
            close(fd);
        } else if (head.type == WIRE_FORGET) {
            uint32_t id;
            read_all(sock, &id, sizeof id, NULL);
        } else if (head.type == WIRE_DECODE) {
            struct wire_decode order;
            read_all(sock, &order, sizeof order, NULL);
            size_t size = head.size - sizeof order;
            av_new_packet(p, (int) size);
            read_all(sock, p->data, size, NULL);
            if (getenv("DUMP")) {
                FILE *dump = fopen(getenv("DUMP"), "ab");
                fwrite(p->data, 1, size, dump);
                fclose(dump);
            }
            if (getenv("DUMP")) {
                av_packet_unref(p);
                done(sock, order.seq, order.surface, 1);
                continue;
            }
            p->pts = (int64_t) order.seq;
            of_seq[order.seq & 65535] = order.surface;
            in++;
            int r = avcodec_send_packet(c, p);
            av_packet_unref(p);
            if (r) fprintf(stderr, "server: unit %llu: %s\n", (unsigned long long) order.seq, av_err2str(r));
            while (avcodec_receive_frame(c, f) == 0) {
                uint64_t seq = (uint64_t) f->pts;
                struct surface *s = &surfaces[of_seq[seq & 65535] & 255];
                const AVPixFmtDescriptor *of = av_pix_fmt_desc_get(f->format);
                if (!planar++) fprintf(stderr, "server: first picture %llu %s %dx%d surface %x map %p\n", (unsigned long long) seq, of->name, f->width, f->height, s->about.id, (void *) s->map);
                if (!s->map || s->map == MAP_FAILED) continue;
                int bytes = s->about.format == FORMAT_P010 ? 2 : 1;
                if (f->width != (int) s->about.width || f->height != (int) s->about.height) fprintf(stderr, "server: frame %dx%d into %ux%u\n", f->width, f->height, s->about.width, s->about.height);
                for (uint32_t y = 0; y < s->about.height && (int) y < f->height; y++) for (uint32_t x = 0; x < s->about.width; x++) {
                    uint8_t *to = s->map + (size_t) y * s->about.stride + (size_t) x * (size_t) bytes;
                    if (bytes == 1) *to = f->data[0][(int) y * f->linesize[0] + (int) x];
                    else *(uint16_t *) to = (uint16_t) (((uint16_t *) (f->data[0] + (int) y * f->linesize[0]))[x] << 6);
                }
                for (uint32_t y = 0; y < (s->about.height + 1) / 2; y++) for (uint32_t x = 0; x < (s->about.width + 1) / 2; x++) for (int k = 0; k < 2; k++) {
                    uint8_t *to = s->map + s->about.uv_offset + (size_t) y * s->about.stride + ((size_t) x * 2 + (size_t) k) * (size_t) bytes;
                    if (bytes == 1) *to = f->data[1 + k][(int) y * f->linesize[1 + k] + (int) x];
                    else *(uint16_t *) to = (uint16_t) (((uint16_t *) (f->data[1 + k] + (int) y * f->linesize[1 + k]))[x] << 6);
                }
                shown++;
                done(sock, seq, s->about.id, 1);
            }
            if (order.flags & DECODE_SILENT) done(sock, order.seq, order.surface, 1);
        }
    }
    fprintf(stderr, "server: %s, %ld units, %ld pictures\n", codec->name, in, shown);
out:
    close(sock);
    return NULL;
}

int main(int argc, char **argv) {
    int sock = socket(AF_UNIX, SOCK_STREAM, 0);
    struct sockaddr_un at = {.sun_family = AF_UNIX};
    snprintf(at.sun_path, sizeof at.sun_path, "%s", argv[1]);
    unlink(argv[1]);
    if (bind(sock, (struct sockaddr *) &at, sizeof at) || listen(sock, 8)) return 1;
    for (;;) {
        int c = accept(sock, NULL, NULL);
        pthread_t t;
        pthread_create(&t, NULL, serve, (void *) (intptr_t) c);
        pthread_detach(t);
    }
}
