#ifndef OMA_VIDEO_STREAMS_H
#define OMA_VIDEO_STREAMS_H

#include <stddef.h>
#include <stdint.h>
#include <va/va.h>

struct slice {
    const void *param;
    const uint8_t *data;
    size_t size;
};

struct picture {
    const void *pic;
    const void *matrix;
    const struct slice *slices;
    int slice_count;
    int width, height, second_field, reorders;
    VAProfile profile;
};

struct stream {
    uint8_t *out;
    size_t cap, size;
    uint8_t *scratch;
    uint8_t *known;
    size_t known_size;
};

#define KNOWN_ROOM 8192

int h264_unit(struct stream *s, const struct picture *p);
int hevc_unit(struct stream *s, const struct picture *p);
int vp9_unit(struct stream *s, const struct picture *p, int *silent);
#endif
