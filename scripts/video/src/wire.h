#ifndef OMA_VIDEO_WIRE_H
#define OMA_VIDEO_WIRE_H

#include <stdint.h>

#define WIRE_VERSION 1
#define WIRE_SOCKET "omalauncher-video"

enum { CODEC_H264, CODEC_HEVC, CODEC_VP9, CODEC_AV1, CODEC_VP8, CODECS };
enum { WIRE_OPEN = 1, WIRE_SURFACE, WIRE_FORGET, WIRE_DECODE, WIRE_DONE };
enum { FORMAT_NV12, FORMAT_P010 };
enum { DECODE_SETUP = 1, DECODE_SILENT = 2 };

struct wire_head {
    uint32_t type, size;
};

struct wire_open {
    uint32_t version, codec, width, height, ten_bit;
};

struct wire_opened {
    uint32_t ok, codecs, reorders;
};

struct wire_surface {
    uint32_t id, width, height, format, stride, uv_offset, size;
};

struct wire_decode {
    uint64_t seq;
    uint32_t surface, flags;
};

struct wire_done {
    uint64_t seq;
    uint32_t surface, ok;
};

#endif
