#include <stdlib.h>
#include "bits.h"
#include "streams.h"

enum { NAL_IRAP_FIRST = 16, NAL_IDR_FIRST = 19, NAL_IDR_LAST = 20, NAL_IRAP_LAST = 23, NAL_VPS = 32, NAL_SPS, NAL_PPS };

static int log2_up(unsigned v) {
    int n = 0;
    while ((1u << n) < v) n++;
    return n;
}

static void put_tier(struct writer *w, const struct picture *p) {
    static const struct { int samples, level; } levels[] = {{552960, 90}, {983040, 93}, {2228224, 123}, {8912896, 153}, {35651584, 183}};
    int deep = p->profile == VAProfileHEVCMain10, level = 186;
    for (int i = (int) (sizeof levels / sizeof *levels) - 1; i >= 0; i--) if (p->width * p->height <= levels[i].samples) level = levels[i].level;
    put(w, deep ? 2 : 1, 8);
    put(w, deep ? 0x20000000 : 0x60000000, 32);
    put(w, 9, 4);
    put(w, 0, 22);
    put(w, 0, 22);
    put(w, level, 8);
}

static size_t finish(uint8_t *out, size_t cap, int type, struct writer *w) {
    put_stop(w);
    return nal(out, cap, (const uint8_t[]) {(uint8_t) (type << 1), 1}, 2, w);
}

static size_t vps(uint8_t *out, size_t cap, const struct picture *p, const VAPictureParameterBufferHEVC *pp) {
    uint8_t raw[128];
    struct writer w = writer_on(raw, sizeof raw);
    put(&w, 0, 4);
    put(&w, 3, 2);
    put(&w, 0, 6);
    put(&w, 0, 3);
    put(&w, 1, 1);
    put(&w, 0xffff, 16);
    put_tier(&w, p);
    put(&w, 1, 1);
    put_ue(&w, pp->sps_max_dec_pic_buffering_minus1);
    put_ue(&w, 0);
    put_ue(&w, 0);
    put(&w, 0, 6);
    put_ue(&w, 0);
    put(&w, 0, 2);
    return finish(out, cap, NAL_VPS, &w);
}

static void put_list(struct writer *w, const uint8_t *list, int n, int dc) {
    put(w, 1, 1);
    int last = 8;
    if (dc) {
        put_se(w, dc - 8);
        last = dc;
    }
    for (int i = 0; i < n; i++) {
        put_se(w, (int8_t) (list[i] - last));
        last = list[i];
    }
}

static size_t sps(uint8_t *out, size_t cap, const struct picture *p, const VAPictureParameterBufferHEVC *pp) {
    uint8_t raw[8192];
    struct writer w = writer_on(raw, sizeof raw);
    const VAIQMatrixBufferHEVC *m = p->matrix;
    put(&w, 0, 4);
    put(&w, 0, 3);
    put(&w, 1, 1);
    put_tier(&w, p);
    put_ue(&w, 0);
    put_ue(&w, 1);
    put_ue(&w, pp->pic_width_in_luma_samples);
    put_ue(&w, pp->pic_height_in_luma_samples);
    int right = (pp->pic_width_in_luma_samples - p->width) / 2, bottom = (pp->pic_height_in_luma_samples - p->height) / 2;
    int crop = (right > 0 && right < 32) || (bottom > 0 && bottom < 32);
    put(&w, crop, 1);
    if (crop) {
        put_ue(&w, 0);
        put_ue(&w, right > 0 && right < 32 ? right : 0);
        put_ue(&w, 0);
        put_ue(&w, bottom > 0 && bottom < 32 ? bottom : 0);
    }
    put_ue(&w, pp->bit_depth_luma_minus8);
    put_ue(&w, pp->bit_depth_chroma_minus8);
    put_ue(&w, pp->log2_max_pic_order_cnt_lsb_minus4);
    put(&w, 1, 1);
    put_ue(&w, pp->sps_max_dec_pic_buffering_minus1);
    put_ue(&w, 0);
    put_ue(&w, 0);
    put_ue(&w, pp->log2_min_luma_coding_block_size_minus3);
    put_ue(&w, pp->log2_diff_max_min_luma_coding_block_size);
    put_ue(&w, pp->log2_min_transform_block_size_minus2);
    put_ue(&w, pp->log2_diff_max_min_transform_block_size);
    put_ue(&w, pp->max_transform_hierarchy_depth_inter);
    put_ue(&w, pp->max_transform_hierarchy_depth_intra);
    int lists = pp->pic_fields.bits.scaling_list_enabled_flag;
    put(&w, lists, 1);
    if (lists) {
        put(&w, m != NULL, 1);
        if (m) {
            for (int i = 0; i < 6; i++) put_list(&w, m->ScalingList4x4[i], 16, 0);
            for (int i = 0; i < 6; i++) put_list(&w, m->ScalingList8x8[i], 64, 0);
            for (int i = 0; i < 6; i++) put_list(&w, m->ScalingList16x16[i], 64, m->ScalingListDC16x16[i]);
            for (int i = 0; i < 2; i++) put_list(&w, m->ScalingList32x32[i], 64, m->ScalingListDC32x32[i]);
        }
    }
    put(&w, pp->pic_fields.bits.amp_enabled_flag, 1);
    put(&w, pp->slice_parsing_fields.bits.sample_adaptive_offset_enabled_flag, 1);
    int pcm = pp->pic_fields.bits.pcm_enabled_flag;
    put(&w, pcm, 1);
    if (pcm) {
        put(&w, pp->pcm_sample_bit_depth_luma_minus1, 4);
        put(&w, pp->pcm_sample_bit_depth_chroma_minus1, 4);
        put_ue(&w, pp->log2_min_pcm_luma_coding_block_size_minus3);
        put_ue(&w, pp->log2_diff_max_min_pcm_luma_coding_block_size);
        put(&w, pp->pic_fields.bits.pcm_loop_filter_disabled_flag, 1);
    }
    put_ue(&w, 0);
    put(&w, pp->slice_parsing_fields.bits.long_term_ref_pics_present_flag, 1);
    if (pp->slice_parsing_fields.bits.long_term_ref_pics_present_flag) put_ue(&w, 0);
    put(&w, pp->slice_parsing_fields.bits.sps_temporal_mvp_enabled_flag, 1);
    put(&w, pp->pic_fields.bits.strong_intra_smoothing_enabled_flag, 1);
    put(&w, 0, 2);
    return finish(out, cap, NAL_SPS, &w);
}

static size_t pps(uint8_t *out, size_t cap, const VAPictureParameterBufferHEVC *pp) {
    uint8_t raw[1024];
    struct writer w = writer_on(raw, sizeof raw);
    put_ue(&w, 0);
    put_ue(&w, 0);
    put(&w, pp->slice_parsing_fields.bits.dependent_slice_segments_enabled_flag, 1);
    put(&w, pp->slice_parsing_fields.bits.output_flag_present_flag, 1);
    put(&w, pp->num_extra_slice_header_bits, 3);
    put(&w, pp->pic_fields.bits.sign_data_hiding_enabled_flag, 1);
    put(&w, pp->slice_parsing_fields.bits.cabac_init_present_flag, 1);
    put_ue(&w, pp->num_ref_idx_l0_default_active_minus1);
    put_ue(&w, pp->num_ref_idx_l1_default_active_minus1);
    put_se(&w, pp->init_qp_minus26);
    put(&w, pp->pic_fields.bits.constrained_intra_pred_flag, 1);
    put(&w, pp->pic_fields.bits.transform_skip_enabled_flag, 1);
    put(&w, pp->pic_fields.bits.cu_qp_delta_enabled_flag, 1);
    if (pp->pic_fields.bits.cu_qp_delta_enabled_flag) put_ue(&w, pp->diff_cu_qp_delta_depth);
    put_se(&w, pp->pps_cb_qp_offset);
    put_se(&w, pp->pps_cr_qp_offset);
    put(&w, pp->slice_parsing_fields.bits.pps_slice_chroma_qp_offsets_present_flag, 1);
    put(&w, pp->pic_fields.bits.weighted_pred_flag, 1);
    put(&w, pp->pic_fields.bits.weighted_bipred_flag, 1);
    put(&w, pp->pic_fields.bits.transquant_bypass_enabled_flag, 1);
    put(&w, pp->pic_fields.bits.tiles_enabled_flag, 1);
    put(&w, pp->pic_fields.bits.entropy_coding_sync_enabled_flag, 1);
    if (pp->pic_fields.bits.tiles_enabled_flag) {
        put_ue(&w, pp->num_tile_columns_minus1);
        put_ue(&w, pp->num_tile_rows_minus1);
        put(&w, 0, 1);
        for (int i = 0; i < pp->num_tile_columns_minus1; i++) put_ue(&w, pp->column_width_minus1[i]);
        for (int i = 0; i < pp->num_tile_rows_minus1; i++) put_ue(&w, pp->row_height_minus1[i]);
        put(&w, pp->pic_fields.bits.loop_filter_across_tiles_enabled_flag, 1);
    }
    put(&w, pp->pic_fields.bits.pps_loop_filter_across_slices_enabled_flag, 1);
    put(&w, 1, 1);
    put(&w, pp->slice_parsing_fields.bits.deblocking_filter_override_enabled_flag, 1);
    put(&w, pp->slice_parsing_fields.bits.pps_disable_deblocking_filter_flag, 1);
    if (!pp->slice_parsing_fields.bits.pps_disable_deblocking_filter_flag) {
        put_se(&w, pp->pps_beta_offset_div2);
        put_se(&w, pp->pps_tc_offset_div2);
    }
    put(&w, 0, 1);
    put(&w, pp->slice_parsing_fields.bits.lists_modification_present_flag, 1);
    put_ue(&w, pp->log2_parallel_merge_level_minus2);
    put(&w, pp->slice_parsing_fields.bits.slice_segment_header_extension_present_flag, 1);
    put(&w, 0, 1);
    return finish(out, cap, NAL_PPS, &w);
}

struct near {
    int delta, used;
};

static int closer(const void *a, const void *b) {
    return abs(((const struct near *) a)->delta) - abs(((const struct near *) b)->delta);
}

static void put_references(struct writer *w, const VAPictureParameterBufferHEVC *pp) {
    struct near before[16], after[16];
    int b = 0, a = 0;
    for (int i = 0; i < 15; i++) {
        const VAPictureHEVC *ref = &pp->ReferenceFrames[i];
        if (ref->picture_id == VA_INVALID_SURFACE || ref->flags & (VA_PICTURE_HEVC_INVALID | VA_PICTURE_HEVC_LONG_TERM_REFERENCE)) continue;
        int delta = ref->pic_order_cnt - pp->CurrPic.pic_order_cnt;
        struct near n = {delta, (ref->flags & (VA_PICTURE_HEVC_RPS_ST_CURR_BEFORE | VA_PICTURE_HEVC_RPS_ST_CURR_AFTER)) != 0};
        if (delta < 0) before[b++] = n;
        else if (delta > 0) after[a++] = n;
    }
    qsort(before, (size_t) b, sizeof *before, closer);
    qsort(after, (size_t) a, sizeof *after, closer);
    put_ue(w, (uint32_t) b);
    put_ue(w, (uint32_t) a);
    for (int i = 0, last = 0; i < b; last = before[i++].delta) {
        put_ue(w, (uint32_t) (last - before[i].delta - 1));
        put(w, (uint32_t) before[i].used, 1);
    }
    for (int i = 0, last = 0; i < a; last = after[i++].delta) {
        put_ue(w, (uint32_t) (after[i].delta - last - 1));
        put(w, (uint32_t) after[i].used, 1);
    }
}

static int rewritten(struct writer *w, struct reader *r, int type, const VAPictureParameterBufferHEVC *pp) {
    int first = (int) get(r, 1), dependent = 0;
    put(w, (uint32_t) first, 1);
    if (type >= NAL_IRAP_FIRST && type <= NAL_IRAP_LAST) put(w, get(r, 1), 1);
    uint32_t pps_id = get_ue(r);
    put_ue(w, 0);
    if (!first) {
        if (pp->slice_parsing_fields.bits.dependent_slice_segments_enabled_flag) put(w, (uint32_t) (dependent = (int) get(r, 1)), 1);
        int ctb = 1 << (pp->log2_min_luma_coding_block_size_minus3 + 3 + pp->log2_diff_max_min_luma_coding_block_size);
        int bits = log2_up((unsigned) (((pp->pic_width_in_luma_samples + ctb - 1) / ctb) * ((pp->pic_height_in_luma_samples + ctb - 1) / ctb)));
        put(w, get(r, bits), bits);
    }
    int sets = pp->num_short_term_ref_pic_sets, changed = pps_id != 0;
    if (dependent) return changed;
    put(w, get(r, pp->num_extra_slice_header_bits), pp->num_extra_slice_header_bits);
    put_ue(w, get_ue(r));
    if (pp->slice_parsing_fields.bits.output_flag_present_flag) put(w, get(r, 1), 1);
    if ((type >= NAL_IDR_FIRST && type <= NAL_IDR_LAST) || !sets) return changed;
    int count_bits = pp->log2_max_pic_order_cnt_lsb_minus4 + 4;
    put(w, get(r, count_bits), count_bits);
    if (get(r, 1)) get(r, log2_up((unsigned) sets));
    else r->bits += pp->st_rps_bits;
    put(w, 0, 1);
    put_references(w, pp);
    return 1;
}

static size_t slice(struct stream *s, const VAPictureParameterBufferHEVC *pp, const struct slice *in) {
    const VASliceParameterBufferHEVC *sp = in->param;
    uint8_t *out = s->out + s->size, *raw = s->scratch, *made = s->scratch + in->size + 64;
    size_t room = s->cap - s->size, n = unescape(raw, in->data, in->size);
    if (n < 4 || room < in->size + 8) return 0;
    struct reader r = {.at = raw, .size = n, .bits = 16};
    struct writer w = writer_on(made, n + 256);
    if (!rewritten(&w, &r, raw[0] >> 1 & 63, pp)) {
        memcpy(out, (const uint8_t[]) {0, 0, 0, 1}, 4);
        memcpy(out + 4, in->data, in->size);
        return in->size + 4;
    }
    size_t start = sp->slice_data_byte_offset;
    if (start < 3 || start > n || !raw[start - 1]) return 0;
    size_t end = start * 8 - 1 - (size_t) __builtin_ctz(raw[start - 1]);
    if (end < r.bits) return 0;
    copy_bits(&w, &r, end);
    put_stop(&w);
    r.bits = start * 8;
    copy_bits(&w, &r, n * 8);
    return nal(out, room, raw, 2, &w);
}

int hevc_unit(struct stream *s, const struct picture *p) {
    const VAPictureParameterBufferHEVC *pp = p->pic;
    if (!pp || pp->pic_fields.bits.chroma_format_idc != 1 || pp->num_long_term_ref_pic_sps) return 0;
    size_t first = vps(s->out, s->cap, p, pp), second = first ? sps(s->out + first, s->cap - first, p, pp) : 0;
    size_t third = second ? pps(s->out + first + second, s->cap - first - second, pp) : 0, n;
    if (!third) return 0;
    s->size = first + second + third;
    settle_headers(s->out, &s->size, s->known, &s->known_size, KNOWN_ROOM, (p->slices[0].data[0] >> 1 & 63) >= NAL_IRAP_FIRST);
    for (int i = 0; i < p->slice_count; i++) {
        if (!(n = slice(s, pp, &p->slices[i]))) return 0;
        s->size += n;
    }
    return 1;
}
