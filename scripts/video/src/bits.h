#ifndef OMA_VIDEO_BITS_H
#define OMA_VIDEO_BITS_H

#include <stddef.h>
#include <stdint.h>
#include <string.h>

struct writer {
    uint8_t *at;
    size_t cap, bits;
    int full;
};

struct reader {
    const uint8_t *at;
    size_t size, bits;
};

static inline struct writer writer_on(uint8_t *at, size_t cap) {
    return (struct writer) {.at = at, .cap = cap};
}

static inline void put(struct writer *w, uint32_t value, int n) {
    for (int i = n - 1; i >= 0; i--, w->bits++) {
        size_t byte = w->bits >> 3;
        if (byte >= w->cap) {
            w->full = 1;
            return;
        }
        int shift = 7 - (int) (w->bits & 7);
        if (shift == 7) w->at[byte] = 0;
        w->at[byte] |= (uint8_t) (((value >> i) & 1) << shift);
    }
}

static inline void put_ue(struct writer *w, uint32_t v) {
    int n = 32 - __builtin_clz(v + 1);
    put(w, 0, n - 1);
    put(w, v + 1, n);
}

static inline void put_se(struct writer *w, int32_t v) {
    put_ue(w, v > 0 ? (uint32_t) v * 2 - 1 : (uint32_t) -v * 2);
}

static inline void put_stop(struct writer *w) {
    put(w, 1, 1);
    while (w->bits & 7) put(w, 0, 1);
}

static inline uint32_t get(struct reader *r, int n) {
    uint32_t v = 0;
    for (int i = 0; i < n; i++, r->bits++) {
        size_t byte = r->bits >> 3;
        v = v << 1 | (byte < r->size ? r->at[byte] >> (7 - (r->bits & 7)) & 1 : 0);
    }
    return v;
}

static inline uint32_t get_ue(struct reader *r) {
    int zeros = 0;
    while (zeros < 32 && (r->bits >> 3) < r->size && !get(r, 1)) zeros++;
    return zeros >= 32 ? 0 : (1u << zeros) - 1 + get(r, zeros);
}

static inline int32_t get_se(struct reader *r) {
    uint32_t v = get_ue(r);
    return v & 1 ? (int32_t) (v / 2 + 1) : -(int32_t) (v / 2);
}

static inline void copy_bits(struct writer *w, struct reader *r, size_t end) {
    while (r->bits < end && (w->bits & 7)) put(w, get(r, 1), 1);
    size_t whole = end > r->bits ? (end - r->bits) >> 3 : 0;
    size_t to = w->bits >> 3, from = r->bits >> 3;
    int shift = (int) (r->bits & 7);
    if (to + whole > w->cap || from + whole > r->size) {
        w->full = 1;
        return;
    }
    if (!shift) memcpy(w->at + to, r->at + from, whole);
    else for (size_t i = 0; i < whole; i++) w->at[to + i] = (uint8_t) (r->at[from + i] << shift | (from + i + 1 < r->size ? r->at[from + i + 1] >> (8 - shift) : 0));
    w->bits += whole * 8;
    r->bits += whole * 8;
    while (r->bits < end) put(w, get(r, 1), 1);
}

static inline size_t unescape(uint8_t *out, const uint8_t *in, size_t n) {
    size_t o = 0;
    int zeros = 0;
    for (size_t i = 0; i < n; i++) {
        if (zeros >= 2 && in[i] == 3) {
            zeros = 0;
            continue;
        }
        zeros = in[i] ? 0 : zeros + 1;
        out[o++] = in[i];
    }
    return o;
}

static inline size_t escape(uint8_t *out, size_t cap, const uint8_t *in, size_t n) {
    size_t o = 0;
    int zeros = 0;
    for (size_t i = 0; i < n; i++) {
        if (o + 2 > cap) return 0;
        if (zeros >= 2 && in[i] <= 3) {
            out[o++] = 3;
            zeros = 0;
        }
        zeros = in[i] ? 0 : zeros + 1;
        out[o++] = in[i];
    }
    return o;
}

static inline size_t nal(uint8_t *out, size_t cap, const uint8_t *header, size_t header_size, const struct writer *w) {
    if (w->full || cap < 4 + header_size) return 0;
    memcpy(out, (const uint8_t[]) {0, 0, 0, 1}, 4);
    memcpy(out + 4, header, header_size);
    size_t n = escape(out + 4 + header_size, cap - 4 - header_size, w->at, (w->bits + 7) >> 3);
    return n ? 4 + header_size + n : 0;
}

static inline void settle_headers(uint8_t *at, size_t *size, uint8_t *known, size_t *known_size, size_t room, int must) {
    if (!must && *size == *known_size && !memcmp(at, known, *size)) {
        *size = 0;
        return;
    }
    *known_size = *size <= room ? *size : 0;
    memcpy(known, at, *known_size);
}

#endif
