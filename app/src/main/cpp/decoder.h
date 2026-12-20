#ifndef OMA_DECODER_H
#define OMA_DECODER_H

#include <stdatomic.h>
#include <stddef.h>
#include <stdint.h>
#include "wire.h"

enum { NEXT_NOTHING, NEXT_PICTURE, NEXT_SHAPE, NEXT_END, NEXT_BROKEN };
enum { AS_DECODED = 1 };

struct decoder;

struct target {
    int fd;
    size_t size;
    uint32_t width, height, stride, uv_offset;
    int deep;
    uint8_t *map;
    void *buffer, *memory;
};

struct shape {
    int32_t width, height, left, top, right, bottom;
};

struct next {
    int kind;
    uint64_t time;
    size_t index;
    const uint8_t *bytes;
    size_t size;
    void *image;
    int deep;
};

void decoder_names(int codec, const char *name);
int decoder_known(int codec);
struct decoder *decoder_open(int codec, uint32_t width, uint32_t height, int deep, int flags);
void decoder_close(struct decoder *d);
uint8_t *decoder_room(struct decoder *d, size_t size, size_t *index, const atomic_int *stop);
int decoder_queue(struct decoder *d, size_t index, size_t size, uint64_t time);
int decoder_end(struct decoder *d, const atomic_int *stop);
int decoder_flush(struct decoder *d);
int decoder_next(struct decoder *d, struct next *out);
struct shape decoder_shape(struct decoder *d);
int decoder_copy(struct decoder *d, const struct next *from, struct target *to);
void decoder_done(struct decoder *d, struct next *from);
int target_open(struct decoder *d, struct target *t);
void target_close(struct target *t);

#endif
