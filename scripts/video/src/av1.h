#ifndef OMA_VIDEO_AV1_H
#define OMA_VIDEO_AV1_H

#include <va/va.h>
#include "streams.h"

struct av1_slot {
    VASurfaceID surface;
    uint32_t order;
    int32_t motion[7][6];
};

struct av1_state {
    struct av1_slot slots[8];
    int started, waiting;
    VADecPictureParameterBufferAV1 last;
    VASliceParameterBufferAV1 *tiles;
    uint8_t *data;
    size_t data_size;
    int tile_count;
};

int av1_unit(struct stream *s, const struct picture *p, struct av1_state *state);
void av1_free(struct av1_state *state);

#endif
