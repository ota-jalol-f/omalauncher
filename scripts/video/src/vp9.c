#include "bits.h"
#include "streams.h"

int vp9_unit(struct stream *s, const struct picture *p, int *silent) {
    if (p->slice_count != 1 || p->slices[0].size < 4) return 0;
    const uint8_t *data = p->slices[0].data;
    size_t n = p->slices[0].size;
    if (s->cap - s->size < n + 16) return 0;
    uint8_t *out = s->out + s->size;
    memcpy(out, data, n);
    struct reader r = {.at = data, .size = n};
    if (get(&r, 2) != 2) return 0;
    int low = (int) get(&r, 1), high = (int) get(&r, 1), profile = low | high << 1;
    if (profile == 3) get(&r, 1);
    if (get(&r, 1)) return 0;
    int inter = (int) get(&r, 1), shown = (int) get(&r, 1), resilient = (int) get(&r, 1);
    if (shown) {
        s->size += n;
        return 1;
    }
    uint32_t refresh = 0xff;
    if (inter) {
        int intra_only = (int) get(&r, 1);
        if (!resilient) get(&r, 2);
        if (intra_only) {
            get(&r, 24);
            if (profile > 0) {
                if (profile >= 2) get(&r, 1);
                if (get(&r, 3) != 7) {
                    get(&r, 1);
                    if (profile & 1) get(&r, 3);
                } else if (profile & 1) {
                    get(&r, 1);
                }
            }
        }
        refresh = get(&r, 8);
    }
    if (!refresh) {
        *silent = 1;
        s->size += n;
        return 1;
    }
    struct writer w = writer_on(out + n, 2);
    put(&w, 2, 2);
    put(&w, low, 1);
    put(&w, high, 1);
    if (profile == 3) put(&w, 0, 1);
    put(&w, 1, 1);
    put(&w, (uint32_t) __builtin_ctz(refresh), 3);
    size_t show = (w.bits + 7) >> 3;
    uint8_t *index = out + n + show, marker = 0xc0 | 3 << 3 | 1;
    *index++ = marker;
    const size_t sizes[2] = {n, show};
    for (int f = 0; f < 2; f++) for (int b = 0; b < 4; b++) *index++ = (uint8_t) (sizes[f] >> (8 * b));
    *index++ = marker;
    s->size += (size_t) (index - out);
    return 1;
}
