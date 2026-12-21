#include <stdlib.h>
#include "av1.h"
#include "bits.h"

enum { KEY, INTER, INTRA_ONLY, SWITCH };
enum { OBU_SEQUENCE = 1, OBU_FRAME = 6 };
enum { IDENTITY, TRANSLATION, ROTZOOM, AFFINE };
enum { NO_PRIMARY = 7, ALL_SLOTS = 0xff };

typedef VADecPictureParameterBufferAV1 Pic;

struct frame {
    const Pic *pp;
    const struct av1_state *state;
    int width, height, coded_width, intra, resilient, shown, type, planes;
    uint32_t refresh;
    uint8_t refs[7];
};

static void put_signed(struct writer *w, int v, int n) {
    put(w, (uint32_t) v & ((1u << n) - 1), n);
}

static void put_ns(struct writer *w, uint32_t v, uint32_t n) {
    int bits = 32 - __builtin_clz(n);
    uint32_t m = (1u << bits) - n;
    if (v < m) {
        put(w, v, bits - 1);
    } else {
        put(w, (v + m) >> 1, bits - 1);
        put(w, (v + m) & 1, 1);
    }
}

static int log2_over(int block, int target) {
    int k = 0;
    while ((block << k) < target) k++;
    return k;
}

static int least(int a, int b) {
    return a < b ? a : b;
}

static int most(int a, int b) {
    return a > b ? a : b;
}

static void put_sequence(struct writer *w, const struct picture *p, const Pic *pp) {
    put(w, pp->profile, 3);
    put(w, 0, 2);
    put(w, 0, 2);
    put(w, 0, 5);
    put(w, 0, 12);
    put(w, p->width * p->height <= 2228224 ? 9 : 13, 5);
    put(w, 0, 1);
    put(w, 15, 4);
    put(w, 15, 4);
    put(w, (uint32_t) p->width - 1, 16);
    put(w, (uint32_t) p->height - 1, 16);
    put(w, 0, 1);
    put(w, pp->seq_info_fields.fields.use_128x128_superblock, 1);
    put(w, pp->seq_info_fields.fields.enable_filter_intra, 1);
    put(w, pp->seq_info_fields.fields.enable_intra_edge_filter, 1);
    put(w, pp->seq_info_fields.fields.enable_interintra_compound, 1);
    put(w, pp->seq_info_fields.fields.enable_masked_compound, 1);
    put(w, 1, 1);
    put(w, pp->seq_info_fields.fields.enable_dual_filter, 1);
    int hints = pp->seq_info_fields.fields.enable_order_hint;
    put(w, hints, 1);
    if (hints) {
        put(w, pp->seq_info_fields.fields.enable_jnt_comp, 1);
        put(w, 1, 1);
    }
    put(w, 1, 1);
    put(w, 1, 1);
    if (hints) put(w, pp->order_hint_bits_minus_1, 3);
    put(w, 1, 1);
    put(w, pp->seq_info_fields.fields.enable_cdef, 1);
    put(w, 1, 1);
    put(w, pp->bit_depth_idx != 0, 1);
    int mono = pp->seq_info_fields.fields.mono_chrome;
    put(w, mono, 1);
    put(w, 0, 1);
    put(w, pp->seq_info_fields.fields.color_range, 1);
    if (!mono) {
        put(w, 0, 2);
        put(w, 1, 1);
    }
    put(w, pp->seq_info_fields.fields.film_grain_params_present, 1);
    put_stop(w);
}

static int hint_bits(const Pic *pp) {
    return pp->seq_info_fields.fields.enable_order_hint ? pp->order_hint_bits_minus_1 + 1 : 0;
}

static void put_size(struct writer *w, const struct frame *f, int override) {
    if (override) {
        put(w, (uint32_t) f->width - 1, 16);
        put(w, (uint32_t) f->height - 1, 16);
    }
    put(w, f->pp->pic_info_fields.bits.use_superres, 1);
    if (f->pp->pic_info_fields.bits.use_superres) put(w, f->pp->superres_scale_denominator - 9u, 3);
    put(w, 0, 1);
}

static void put_tiles(struct writer *w, const struct frame *f) {
    const Pic *pp = f->pp;
    int wide = pp->seq_info_fields.fields.use_128x128_superblock, shift = wide ? 5 : 4, size = shift + 2;
    int mi_cols = 2 * ((f->coded_width + 7) >> 3), mi_rows = 2 * ((f->height + 7) >> 3);
    int cols = (mi_cols + (1 << shift) - 1) >> shift, rows = (mi_rows + (1 << shift) - 1) >> shift;
    int widest = 4096 >> size, area = (4096 * 2304) >> (2 * size);
    int least_cols = log2_over(widest, cols), most_cols = log2_over(1, least(cols, 64)), most_rows = log2_over(1, least(rows, 64));
    int least_tiles = most(least_cols, log2_over(area, rows * cols));
    int uniform = pp->pic_info_fields.bits.uniform_tile_spacing_flag, cols_log2, rows_log2;
    put(w, uniform, 1);
    if (uniform) {
        for (cols_log2 = least_cols; cols_log2 < most_cols; cols_log2++) {
            int each = (cols + (1 << cols_log2) - 1) >> cols_log2;
            int enough = (cols + each - 1) / each >= pp->tile_cols;
            put(w, !enough, 1);
            if (enough) break;
        }
        for (rows_log2 = most(least_tiles - cols_log2, 0); rows_log2 < most_rows; rows_log2++) {
            int each = (rows + (1 << rows_log2) - 1) >> rows_log2;
            int enough = (rows + each - 1) / each >= pp->tile_rows;
            put(w, !enough, 1);
            if (enough) break;
        }
    } else {
        int biggest = 0;
        for (int i = 0, at = 0; i < pp->tile_cols; i++) {
            int room = least(cols - at, widest), own = i == pp->tile_cols - 1 ? cols - at : pp->width_in_sbs_minus_1[i] + 1;
            put_ns(w, (uint32_t) own - 1, (uint32_t) room);
            biggest = most(biggest, own);
            at += own;
        }
        int tallest = most((least_tiles > 0 ? (rows * cols) >> (least_tiles + 1) : rows * cols) / biggest, 1);
        for (int i = 0, at = 0; i < pp->tile_rows; i++) {
            int room = least(rows - at, tallest), own = i == pp->tile_rows - 1 ? rows - at : pp->height_in_sbs_minus_1[i] + 1;
            put_ns(w, (uint32_t) own - 1, (uint32_t) room);
            at += own;
        }
        cols_log2 = log2_over(1, pp->tile_cols);
        rows_log2 = log2_over(1, pp->tile_rows);
    }
    if (cols_log2 || rows_log2) {
        put(w, pp->context_update_tile_id, cols_log2 + rows_log2);
        put(w, 3, 2);
    }
}

static void put_delta(struct writer *w, int v) {
    put(w, v != 0, 1);
    if (v) put_signed(w, v, 7);
}

static void put_quantizer(struct writer *w, const struct frame *f) {
    const Pic *pp = f->pp;
    put(w, pp->base_qindex, 8);
    put_delta(w, pp->y_dc_delta_q);
    if (f->planes > 1) {
        int apart = pp->u_dc_delta_q != pp->v_dc_delta_q || pp->u_ac_delta_q != pp->v_ac_delta_q;
        put(w, apart, 1);
        put_delta(w, pp->u_dc_delta_q);
        put_delta(w, pp->u_ac_delta_q);
        if (apart) {
            put_delta(w, pp->v_dc_delta_q);
            put_delta(w, pp->v_ac_delta_q);
        }
    }
    put(w, pp->qmatrix_fields.bits.using_qmatrix, 1);
    if (!pp->qmatrix_fields.bits.using_qmatrix) return;
    put(w, pp->qmatrix_fields.bits.qm_y, 4);
    put(w, pp->qmatrix_fields.bits.qm_u, 4);
    if (f->planes > 1) put(w, pp->qmatrix_fields.bits.qm_v, 4);
}

static void put_segments(struct writer *w, const struct frame *f) {
    static const uint8_t bits[8] = {8, 6, 6, 6, 6, 3, 0, 0};
    const VASegmentationStructAV1 *seg = &f->pp->seg_info;
    put(w, seg->segment_info_fields.bits.enabled, 1);
    if (!seg->segment_info_fields.bits.enabled) return;
    int update = 1;
    if (!f->resilient && !f->intra && f->pp->primary_ref_frame != NO_PRIMARY) {
        put(w, seg->segment_info_fields.bits.update_map, 1);
        if (seg->segment_info_fields.bits.update_map) put(w, seg->segment_info_fields.bits.temporal_update, 1);
        put(w, update = seg->segment_info_fields.bits.update_data, 1);
    }
    if (!update) return;
    for (int i = 0; i < 8; i++) for (int k = 0; k < 8; k++) {
        int on = seg->feature_mask[i] >> k & 1;
        put(w, on, 1);
        if (!on || !bits[k]) continue;
        if (k < 5) put_signed(w, seg->feature_data[i][k], bits[k] + 1);
        else put(w, (uint32_t) seg->feature_data[i][k], bits[k]);
    }
}

static int lossless(const Pic *pp) {
    if (pp->y_dc_delta_q || pp->u_dc_delta_q || pp->u_ac_delta_q || pp->v_dc_delta_q || pp->v_ac_delta_q) return 0;
    for (int i = 0; i < 8; i++) {
        int q = pp->base_qindex;
        if (pp->seg_info.segment_info_fields.bits.enabled && pp->seg_info.feature_mask[i] & 1) q += pp->seg_info.feature_data[i][0];
        if (q > 0) return 0;
    }
    return 1;
}

static void put_deblock(struct writer *w, const struct frame *f) {
    const Pic *pp = f->pp;
    put(w, pp->filter_level[0], 6);
    put(w, pp->filter_level[1], 6);
    if (f->planes > 1 && (pp->filter_level[0] || pp->filter_level[1])) {
        put(w, pp->filter_level_u, 6);
        put(w, pp->filter_level_v, 6);
    }
    put(w, pp->loop_filter_info_fields.bits.sharpness_level, 3);
    put(w, pp->loop_filter_info_fields.bits.mode_ref_delta_enabled, 1);
    if (!pp->loop_filter_info_fields.bits.mode_ref_delta_enabled) return;
    put(w, 1, 1);
    for (int i = 0; i < 8; i++) {
        put(w, 1, 1);
        put_signed(w, pp->ref_deltas[i], 7);
    }
    for (int i = 0; i < 2; i++) {
        put(w, 1, 1);
        put_signed(w, pp->mode_deltas[i], 7);
    }
}

static void put_restoration(struct writer *w, const struct frame *f) {
    static const uint8_t code[4] = {0, 2, 3, 1};
    const Pic *pp = f->pp;
    int types[3] = {pp->loop_restoration_fields.bits.yframe_restoration_type, pp->loop_restoration_fields.bits.cbframe_restoration_type, pp->loop_restoration_fields.bits.crframe_restoration_type};
    int any = 0, chroma = 0;
    for (int i = 0; i < f->planes; i++) {
        put(w, code[types[i]], 2);
        any |= types[i];
        if (i) chroma |= types[i];
    }
    if (!any) return;
    int shift = pp->loop_restoration_fields.bits.lr_unit_shift;
    if (pp->seq_info_fields.fields.use_128x128_superblock) {
        put(w, shift > 1, 1);
    } else {
        put(w, shift > 0, 1);
        if (shift) put(w, shift > 1, 1);
    }
    if (chroma && f->planes > 1) put(w, pp->loop_restoration_fields.bits.lr_uv_shift, 1);
}

static int distance(const Pic *pp, uint32_t a, uint32_t b) {
    int bits = hint_bits(pp);
    if (!bits) return 0;
    int diff = (int) a - (int) b, m = 1 << (bits - 1);
    return (diff & (m - 1)) - (diff & m);
}

static int skip_mode_possible(const struct frame *f) {
    const Pic *pp = f->pp;
    if (f->intra || !pp->mode_control_fields.bits.reference_select || !hint_bits(pp)) return 0;
    int ahead = -1, behind = -1;
    uint32_t ahead_order = 0, behind_order = 0;
    for (int i = 0; i < 7; i++) {
        uint32_t order = f->state->slots[f->refs[i]].order;
        int d = distance(pp, order, pp->order_hint);
        if (d < 0 && (behind < 0 || distance(pp, order, behind_order) > 0)) {
            behind = i;
            behind_order = order;
        } else if (d > 0 && (ahead < 0 || distance(pp, order, ahead_order) < 0)) {
            ahead = i;
            ahead_order = order;
        }
    }
    if (behind < 0) return 0;
    if (ahead >= 0) return 1;
    for (int i = 0; i < 7; i++) if (distance(pp, f->state->slots[f->refs[i]].order, behind_order) < 0) return 1;
    return 0;
}

static uint32_t recenter(uint32_t r, uint32_t x) {
    return x > 2 * r ? x : x >= r ? (x - r) << 1 : ((r - x) << 1) - 1;
}

static void put_subexp(struct writer *w, uint32_t v, uint32_t count) {
    uint32_t mk = 0;
    for (int i = 0;; i++) {
        int bits = i ? 3 + i - 1 : 3;
        uint32_t a = 1u << bits;
        if (count <= mk + 3 * a) {
            put_ns(w, v - mk, count - mk);
            return;
        }
        int more = v >= mk + a;
        put(w, more, 1);
        if (!more) {
            put(w, v - mk, bits);
            return;
        }
        mk += a;
    }
}

static void put_motion(struct writer *w, const struct frame *f, int type, int at, int32_t value, int32_t before) {
    int abs_bits = 12, precision = 15;
    if (at < 2) {
        int coarse = !f->pp->pic_info_fields.bits.allow_high_precision_mv;
        abs_bits = type == TRANSLATION ? 9 - coarse : 12;
        precision = type == TRANSLATION ? 3 - coarse : 6;
    }
    int shift = 16 - precision, diagonal = at % 3 == 2;
    int32_t mx = 1 << abs_bits, unit = diagonal ? 1 << precision : 0;
    int32_t r = (before >> shift) - unit, v = ((value - (diagonal ? 1 << 16 : 0)) >> shift);
    uint32_t count = (uint32_t) (2 * mx + 1), from = (uint32_t) (r + mx), to = (uint32_t) (v + mx);
    put_subexp(w, from << 1 <= count ? recenter(from, to) : recenter(count - 1 - from, count - 1 - to), count);
}

static const int32_t still[6] = {0, 0, 1 << 16, 0, 0, 1 << 16};

static void motion_of(const Pic *pp, int intra, int32_t out[7][6]) {
    for (int i = 0; i < 7; i++) for (int k = 0; k < 6; k++) out[i][k] = intra || (int) pp->wm[i].wmtype == IDENTITY ? still[k] : pp->wm[i].wmmat[k];
}

static void put_global_motion(struct writer *w, const struct frame *f) {
    if (f->intra) return;
    const Pic *pp = f->pp;
    int primary = f->resilient ? NO_PRIMARY : pp->primary_ref_frame;
    for (int i = 0; i < 7; i++) {
        const int32_t *before = primary == NO_PRIMARY ? still : f->state->slots[f->refs[primary]].motion[i];
        int type = (int) pp->wm[i].wmtype;
        put(w, type != IDENTITY, 1);
        if (type == IDENTITY) continue;
        put(w, type == ROTZOOM, 1);
        if (type != ROTZOOM) put(w, type == TRANSLATION, 1);
        const int32_t *m = pp->wm[i].wmmat;
        if (type >= ROTZOOM) {
            put_motion(w, f, type, 2, m[2], before[2]);
            put_motion(w, f, type, 3, m[3], before[3]);
        }
        if (type == AFFINE) {
            put_motion(w, f, type, 4, m[4], before[4]);
            put_motion(w, f, type, 5, m[5], before[5]);
        }
        put_motion(w, f, type, 0, m[0], before[0]);
        put_motion(w, f, type, 1, m[1], before[1]);
    }
}

static void put_points(struct writer *w, int n, const uint8_t *values, const uint8_t *scaling) {
    put(w, (uint32_t) n, 4);
    for (int i = 0; i < n; i++) {
        put(w, values[i], 8);
        put(w, scaling[i], 8);
    }
}

static void put_grain(struct writer *w, const struct frame *f) {
    const Pic *pp = f->pp;
    const VAFilmGrainStructAV1 *g = &pp->film_grain_info;
    if (!pp->seq_info_fields.fields.film_grain_params_present || !f->shown) return;
    put(w, g->film_grain_info_fields.bits.apply_grain, 1);
    if (!g->film_grain_info_fields.bits.apply_grain) return;
    put(w, g->grain_seed, 16);
    if (f->type == INTER) put(w, 1, 1);
    put_points(w, g->num_y_points, g->point_y_value, g->point_y_scaling);
    int from_luma = f->planes > 1 && g->film_grain_info_fields.bits.chroma_scaling_from_luma, cb = 0, cr = 0;
    if (f->planes > 1) put(w, from_luma, 1);
    if (f->planes > 1 && !from_luma && g->num_y_points) {
        cb = g->num_cb_points;
        cr = g->num_cr_points;
        put_points(w, cb, g->point_cb_value, g->point_cb_scaling);
        put_points(w, cr, g->point_cr_value, g->point_cr_scaling);
    }
    put(w, g->film_grain_info_fields.bits.grain_scaling_minus_8, 2);
    int lag = g->film_grain_info_fields.bits.ar_coeff_lag, luma = 2 * lag * (lag + 1), chroma = luma + (g->num_y_points > 0);
    put(w, lag, 2);
    if (g->num_y_points) for (int i = 0; i < luma; i++) put(w, (uint32_t) (g->ar_coeffs_y[i] + 128), 8);
    if (from_luma || cb) for (int i = 0; i < chroma; i++) put(w, (uint32_t) (g->ar_coeffs_cb[i] + 128), 8);
    if (from_luma || cr) for (int i = 0; i < chroma; i++) put(w, (uint32_t) (g->ar_coeffs_cr[i] + 128), 8);
    put(w, g->film_grain_info_fields.bits.ar_coeff_shift_minus_6, 2);
    put(w, g->film_grain_info_fields.bits.grain_scale_shift, 2);
    if (cb) {
        put(w, g->cb_mult, 8);
        put(w, g->cb_luma_mult, 8);
        put(w, g->cb_offset, 9);
    }
    if (cr) {
        put(w, g->cr_mult, 8);
        put(w, g->cr_luma_mult, 8);
        put(w, g->cr_offset, 9);
    }
    put(w, g->film_grain_info_fields.bits.overlap_flag, 1);
    put(w, g->film_grain_info_fields.bits.clip_to_restricted_range, 1);
}

static void put_header(struct writer *w, const struct picture *p, const struct frame *f) {
    const Pic *pp = f->pp;
    int bits = hint_bits(pp), key_shown = f->type == KEY && f->shown;
    int override = f->width != p->width || f->height != p->height;
    put(w, 0, 1);
    put(w, (uint32_t) f->type, 2);
    put(w, (uint32_t) f->shown, 1);
    if (!f->shown) put(w, 0, 1);
    if (!key_shown) put(w, (uint32_t) f->resilient, 1);
    put(w, pp->pic_info_fields.bits.disable_cdf_update, 1);
    int screen = pp->pic_info_fields.bits.allow_screen_content_tools, whole = screen && pp->pic_info_fields.bits.force_integer_mv;
    put(w, (uint32_t) screen, 1);
    if (screen) put(w, (uint32_t) whole, 1);
    put(w, (uint32_t) override, 1);
    put(w, pp->order_hint, bits);
    if (!f->intra && !f->resilient) put(w, pp->primary_ref_frame, 3);
    if (!key_shown) {
        put(w, f->refresh, 8);
        if (f->resilient && bits) for (int i = 0; i < 8; i++) put(w, f->state->slots[i].order, bits);
    }
    int same_width = f->coded_width == f->width;
    if (f->intra) {
        put_size(w, f, override);
        if (screen && same_width) put(w, pp->pic_info_fields.bits.allow_intrabc, 1);
    } else {
        if (bits) put(w, 0, 1);
        for (int i = 0; i < 7; i++) put(w, f->refs[i], 3);
        if (override && !f->resilient) put(w, 0, 7);
        put_size(w, f, override);
        if (!whole) put(w, pp->pic_info_fields.bits.allow_high_precision_mv, 1);
        put(w, pp->interp_filter == 4, 1);
        if (pp->interp_filter != 4) put(w, pp->interp_filter, 2);
        put(w, pp->pic_info_fields.bits.is_motion_mode_switchable, 1);
        if (!f->resilient && bits) put(w, pp->pic_info_fields.bits.use_ref_frame_mvs, 1);
    }
    if (!pp->pic_info_fields.bits.disable_cdf_update) put(w, pp->pic_info_fields.bits.disable_frame_end_update_cdf, 1);
    put_tiles(w, f);
    put_quantizer(w, f);
    put_segments(w, f);
    int copies = pp->pic_info_fields.bits.allow_intrabc && f->intra, coded_lossless = lossless(pp);
    if (pp->base_qindex) {
        put(w, pp->mode_control_fields.bits.delta_q_present_flag, 1);
        if (pp->mode_control_fields.bits.delta_q_present_flag) {
            put(w, pp->mode_control_fields.bits.log2_delta_q_res, 2);
            if (!copies) {
                put(w, pp->mode_control_fields.bits.delta_lf_present_flag, 1);
                if (pp->mode_control_fields.bits.delta_lf_present_flag) {
                    put(w, pp->mode_control_fields.bits.log2_delta_lf_res, 2);
                    put(w, pp->mode_control_fields.bits.delta_lf_multi, 1);
                }
            }
        }
    }
    if (!coded_lossless && !copies) {
        put_deblock(w, f);
        if (pp->seq_info_fields.fields.enable_cdef) {
            put(w, pp->cdef_damping_minus_3, 2);
            put(w, pp->cdef_bits, 2);
            for (int i = 0; i < 1 << pp->cdef_bits; i++) {
                put(w, pp->cdef_y_strengths[i], 6);
                if (f->planes > 1) put(w, pp->cdef_uv_strengths[i], 6);
            }
        }
    }
    if (!(coded_lossless && same_width) && !copies) put_restoration(w, f);
    if (!coded_lossless) put(w, pp->mode_control_fields.bits.tx_mode == 2, 1);
    if (!f->intra) put(w, pp->mode_control_fields.bits.reference_select, 1);
    if (skip_mode_possible(f)) put(w, pp->mode_control_fields.bits.skip_mode_present, 1);
    if (!f->intra && !f->resilient) put(w, pp->pic_info_fields.bits.allow_warped_motion, 1);
    put(w, pp->mode_control_fields.bits.reduced_tx_set_used, 1);
    put_global_motion(w, f);
    put_grain(w, f);
}

static size_t put_size_bytes(uint8_t *at, size_t v) {
    size_t n = 0;
    do {
        at[n++] = (uint8_t) ((v & 127) | (v > 127 ? 128 : 0));
        v >>= 7;
    } while (v);
    return n;
}

static int put_frame(struct stream *s, const struct picture *p, const struct frame *f, const VASliceParameterBufferAV1 *const *tiles, const uint8_t *const *data, int count) {
    uint8_t head[4096];
    struct writer w = writer_on(head, sizeof head);
    put_header(&w, p, f);
    while (w.bits & 7) put(&w, 0, 1);
    if (count > 1) put(&w, 0, 8);
    if (w.full) return 0;
    size_t header = w.bits >> 3, size = header;
    for (int i = 0; i < count; i++) size += tiles[i]->slice_data_size + (i < count - 1 ? 4 : 0);
    if (s->cap - s->size < size + 16) return 0;
    uint8_t *out = s->out + s->size;
    *out++ = OBU_FRAME << 3 | 2;
    out += put_size_bytes(out, size);
    memcpy(out, head, header);
    out += header;
    for (int i = 0; i < count; i++) {
        uint32_t n = tiles[i]->slice_data_size, less = n - 1;
        if (i < count - 1) for (int b = 0; b < 4; b++) *out++ = (uint8_t) (less >> (8 * b));
        memcpy(out, data[i], n);
        out += n;
    }
    s->size = (size_t) (out - s->out);
    return 1;
}

static int slot_of(const struct av1_state *state, VASurfaceID surface) {
    for (int i = 0; i < 8; i++) if (state->slots[i].surface == surface) return i;
    return -1;
}

static int free_slot(const struct av1_state *state, const Pic *pp) {
    for (int i = 0; i < 8; i++) {
        int used = 0;
        for (int k = 0; k < 8 && !used; k++) used = state->slots[i].surface == pp->ref_frame_map[k];
        if (!used) return i;
    }
    for (int i = 0; i < 8; i++) for (int k = i + 1; k < 8; k++) if (state->slots[i].surface == state->slots[k].surface) return k;
    return -1;
}

static int describe(struct frame *f, const Pic *pp, const struct av1_state *state, int shown, uint32_t refresh) {
    *f = (struct frame) {.pp = pp, .state = state, .width = pp->frame_width_minus1 + 1, .height = pp->frame_height_minus1 + 1, .shown = shown, .refresh = refresh};
    f->coded_width = pp->pic_info_fields.bits.use_superres ? (f->width * 8 + pp->superres_scale_denominator / 2) / pp->superres_scale_denominator : f->width;
    f->type = pp->pic_info_fields.bits.frame_type == SWITCH ? INTER : (int) pp->pic_info_fields.bits.frame_type;
    f->intra = f->type == KEY || f->type == INTRA_ONLY;
    f->resilient = pp->pic_info_fields.bits.frame_type == SWITCH || (f->type == KEY && shown) || pp->pic_info_fields.bits.error_resilient_mode;
    f->planes = pp->seq_info_fields.fields.mono_chrome ? 1 : 3;
    for (int i = 0; i < 7 && !f->intra; i++) {
        int slot = slot_of(state, pp->ref_frame_map[pp->ref_frame_idx[i] & 7]);
        if (slot < 0) return 0;
        f->refs[i] = (uint8_t) slot;
    }
    return 1;
}

static void store(struct av1_state *state, const Pic *pp, uint32_t refresh) {
    int intra = pp->pic_info_fields.bits.frame_type == KEY || pp->pic_info_fields.bits.frame_type == INTRA_ONLY;
    for (int i = 0; i < 8; i++) {
        if (!(refresh >> i & 1)) continue;
        state->slots[i].surface = pp->current_frame;
        state->slots[i].order = pp->order_hint;
        motion_of(pp, intra, state->slots[i].motion);
    }
}

static int resend(struct stream *s, const struct picture *p, struct av1_state *state, const Pic *now) {
    int needed = 0;
    for (int i = 0; i < 8; i++) needed |= now->ref_frame_map[i] == state->last.current_frame;
    state->waiting = 0;
    if (!needed) return 1;
    int slot = free_slot(state, now);
    struct frame f;
    if (slot < 0 || !describe(&f, &state->last, state, 0, 1u << slot)) return 0;
    const VASliceParameterBufferAV1 *tiles[512];
    const uint8_t *data[512];
    size_t at = 0;
    for (int i = 0; i < state->tile_count; i++) {
        tiles[i] = &state->tiles[i];
        data[i] = state->data + at;
        at += state->tiles[i].slice_data_size;
    }
    if (!put_frame(s, p, &f, tiles, data, state->tile_count)) return 0;
    store(state, &state->last, 1u << slot);
    return 1;
}

static int remember(struct av1_state *state, const struct picture *p, const Pic *pp) {
    size_t size = 0;
    for (int i = 0; i < p->slice_count; i++) size += p->slices[i].size;
    uint8_t *data = realloc(state->data, size + 1);
    if (data) state->data = data;
    VASliceParameterBufferAV1 *tiles = realloc(state->tiles, sizeof *tiles * (size_t) p->slice_count);
    if (tiles) state->tiles = tiles;
    if (!data || !tiles) return 0;
    for (int i = 0; i < p->slice_count; i++) {
        tiles[i] = *(const VASliceParameterBufferAV1 *) p->slices[i].param;
        memcpy(data, p->slices[i].data, p->slices[i].size);
        data += p->slices[i].size;
    }
    state->tile_count = p->slice_count;
    state->data_size = size;
    state->last = *pp;
    state->waiting = 1;
    return 1;
}

int av1_unit(struct stream *s, const struct picture *p, struct av1_state *state) {
    const Pic *pp = p->pic;
    int type = pp->pic_info_fields.bits.frame_type, key = type == KEY;
    if (pp->pic_info_fields.bits.large_scale_tile || pp->profile || p->slice_count > 512 || p->slice_count != pp->tile_cols * pp->tile_rows) return 0;
    if (key && !pp->pic_info_fields.bits.show_frame) return 0;
    if (!key && !state->started) return 0;
    if (s->cap - s->size < 64) return 0;
    uint8_t *out = s->out + s->size;
    *out++ = 2 << 3 | 2;
    *out++ = 0;
    s->size += 2;
    uint8_t sequence[64];
    struct writer w = writer_on(sequence, sizeof sequence);
    put_sequence(&w, p, pp);
    size_t n = w.bits >> 3;
    if (w.full || n > 127) return 0;
    if (key || n != s->known_size || memcmp(sequence, s->known, n)) {
        *out++ = OBU_SEQUENCE << 3 | 2;
        *out++ = (uint8_t) n;
        memcpy(out, sequence, n);
        memcpy(s->known, sequence, n);
        s->known_size = n;
        s->size += n + 2;
    }
    if (key) state->waiting = 0;
    if (state->waiting && !resend(s, p, state, pp)) return 0;
    int slot = key ? 0 : free_slot(state, pp);
    uint32_t refresh = key ? ALL_SLOTS : slot < 0 ? 0 : 1u << slot;
    struct frame f;
    if (!describe(&f, pp, state, 1, refresh)) return 0;
    const VASliceParameterBufferAV1 *tiles[512];
    const uint8_t *data[512];
    for (int i = 0; i < p->slice_count; i++) {
        const VASliceParameterBufferAV1 *tile = p->slices[i].param;
        int at = tile->tile_row * pp->tile_cols + tile->tile_column;
        if (at >= p->slice_count) return 0;
        tiles[at] = tile;
        data[at] = p->slices[i].data;
    }
    if (!put_frame(s, p, &f, tiles, data, p->slice_count)) return 0;
    if (refresh) store(state, pp, refresh);
    else if (!remember(state, p, pp)) return 0;
    state->started = 1;
    return 1;
}

void av1_free(struct av1_state *state) {
    free(state->tiles);
    free(state->data);
}
