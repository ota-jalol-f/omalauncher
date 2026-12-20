#include "bits.h"
#include "streams.h"

enum { NAL_IDR = 5, NAL_SPS = 7, NAL_PPS = 8, HIGH = 100, MAIN = 77, BASELINE = 66 };
enum { P_SLICE, B_SLICE, SP_SLICE = 3 };

static const uint8_t zigzag4[16] = {0, 1, 4, 8, 5, 2, 3, 6, 9, 12, 13, 10, 7, 11, 14, 15};
static const uint8_t zigzag8[64] = {
    0, 1, 8, 16, 9, 2, 3, 10, 17, 24, 32, 25, 18, 11, 4, 5, 12, 19, 26, 33, 40, 48, 41, 34, 27, 20, 13, 6, 7, 14, 21, 28,
    35, 42, 49, 56, 57, 50, 43, 36, 29, 22, 15, 23, 30, 37, 44, 51, 58, 59, 52, 45, 38, 31, 39, 46, 53, 60, 61, 54, 47, 55, 62, 63,
};

static int level_for(int blocks, int refs) {
    static const struct { int blocks, dpb, level; } levels[] = {
        {99, 396, 10}, {396, 900, 11}, {396, 2376, 12}, {792, 4752, 21}, {1620, 8100, 22}, {3600, 18000, 31}, {5120, 20480, 32},
        {8192, 32768, 40}, {8704, 34816, 42}, {22080, 110400, 50}, {36864, 184320, 51}, {139264, 696320, 60},
    };
    for (size_t i = 0; i < sizeof levels / sizeof *levels; i++) if (blocks <= levels[i].blocks && blocks * refs <= levels[i].dpb) return levels[i].level;
    return 62;
}

static int flat(const VAIQMatrixBufferH264 *m) {
    const uint8_t *lists[2] = {&m->ScalingList4x4[0][0], &m->ScalingList8x8[0][0]};
    const size_t sizes[2] = {sizeof m->ScalingList4x4, sizeof m->ScalingList8x8};
    for (int l = 0; l < 2; l++) for (size_t i = 0; i < sizes[l]; i++) if (lists[l][i] != 16) return 0;
    return 1;
}

static void put_list(struct writer *w, const uint8_t *list, const uint8_t *order, int n) {
    put(w, 1, 1);
    int last = 8;
    for (int i = 0; i < n; i++) {
        put_se(w, (int8_t) (list[order[i]] - last));
        last = list[order[i]];
    }
}

static int own_counts(const VAPictureParameterBufferH264 *pp) {
    return pp->seq_fields.bits.pic_order_cnt_type == 1;
}

static size_t sps(uint8_t *out, size_t cap, const struct picture *p, const VAPictureParameterBufferH264 *pp) {
    uint8_t raw[256];
    struct writer w = writer_on(raw, sizeof raw);
    int wide = pp->picture_width_in_mbs_minus1 + 1, high = pp->picture_height_in_mbs_minus1 + 1, frames = pp->seq_fields.bits.frame_mbs_only_flag;
    int profile = p->profile == VAProfileH264ConstrainedBaseline && !pp->pic_fields.bits.transform_8x8_mode_flag ? BASELINE : p->profile == VAProfileH264Main ? MAIN : HIGH;
    put(&w, profile, 8);
    put(&w, profile == BASELINE ? 0xc0 : 0, 8);
    put(&w, level_for(wide * high, pp->num_ref_frames), 8);
    put_ue(&w, 0);
    if (profile == HIGH) {
        put_ue(&w, 1);
        put_ue(&w, pp->bit_depth_luma_minus8);
        put_ue(&w, pp->bit_depth_chroma_minus8);
        put(&w, 0, 2);
    }
    put_ue(&w, pp->seq_fields.bits.log2_max_frame_num_minus4);
    if (own_counts(pp)) {
        put_ue(&w, 0);
        put_ue(&w, 12);
    } else {
        put_ue(&w, pp->seq_fields.bits.pic_order_cnt_type);
        if (pp->seq_fields.bits.pic_order_cnt_type == 0) put_ue(&w, pp->seq_fields.bits.log2_max_pic_order_cnt_lsb_minus4);
    }
    put_ue(&w, pp->num_ref_frames);
    put(&w, pp->seq_fields.bits.gaps_in_frame_num_value_allowed_flag, 1);
    put_ue(&w, wide - 1);
    put_ue(&w, high / (frames ? 1 : 2) - 1);
    put(&w, frames, 1);
    if (!frames) put(&w, pp->seq_fields.bits.mb_adaptive_frame_field_flag, 1);
    put(&w, pp->seq_fields.bits.direct_8x8_inference_flag, 1);
    int right = (wide * 16 - p->width) / 2, bottom = (high * 16 - p->height) / (frames ? 2 : 4);
    int crop = (right > 0 && right < 8) || (bottom > 0 && bottom < 16);
    put(&w, crop, 1);
    if (crop) {
        put_ue(&w, 0);
        put_ue(&w, right > 0 && right < 8 ? right : 0);
        put_ue(&w, 0);
        put_ue(&w, bottom > 0 && bottom < 16 ? bottom : 0);
    }
    put(&w, 1, 1);
    put(&w, 0, 8);
    put(&w, 3, 2);
    put_ue(&w, 0);
    put_ue(&w, 0);
    put_ue(&w, 15);
    put_ue(&w, 15);
    put_ue(&w, p->reorders ? pp->num_ref_frames : 0);
    put_ue(&w, pp->num_ref_frames);
    put_stop(&w);
    return nal(out, cap, (const uint8_t[]) {0x60 | NAL_SPS}, 1, &w);
}

static size_t pps(uint8_t *out, size_t cap, const struct picture *p, const VAPictureParameterBufferH264 *pp) {
    uint8_t raw[1024];
    struct writer w = writer_on(raw, sizeof raw);
    const VAIQMatrixBufferH264 *m = p->matrix;
    put_ue(&w, 0);
    put_ue(&w, 0);
    put(&w, pp->pic_fields.bits.entropy_coding_mode_flag, 1);
    put(&w, pp->pic_fields.bits.pic_order_present_flag || own_counts(pp), 1);
    put_ue(&w, 0);
    put_ue(&w, 0);
    put_ue(&w, 0);
    put(&w, pp->pic_fields.bits.weighted_pred_flag, 1);
    put(&w, pp->pic_fields.bits.weighted_bipred_idc, 2);
    put_se(&w, pp->pic_init_qp_minus26);
    put_se(&w, pp->pic_init_qs_minus26);
    put_se(&w, pp->chroma_qp_index_offset);
    put(&w, pp->pic_fields.bits.deblocking_filter_control_present_flag, 1);
    put(&w, pp->pic_fields.bits.constrained_intra_pred_flag, 1);
    put(&w, pp->pic_fields.bits.redundant_pic_cnt_present_flag, 1);
    int eight = pp->pic_fields.bits.transform_8x8_mode_flag, lists = m && !flat(m);
    if (eight || lists || pp->second_chroma_qp_index_offset != pp->chroma_qp_index_offset) {
        put(&w, eight, 1);
        put(&w, lists, 1);
        if (lists) {
            for (int i = 0; i < 6; i++) put_list(&w, m->ScalingList4x4[i], zigzag4, 16);
            if (eight) for (int i = 0; i < 2; i++) put_list(&w, m->ScalingList8x8[i], zigzag8, 64);
        }
        put_se(&w, pp->second_chroma_qp_index_offset);
    }
    put_stop(&w);
    return nal(out, cap, (const uint8_t[]) {0x60 | NAL_PPS}, 1, &w);
}

static size_t stop_bit(const uint8_t *at, size_t n) {
    while (n && !at[n - 1]) n--;
    return n ? n * 8 - (size_t) __builtin_ctz(at[n - 1]) : 0;
}

static size_t slice(struct stream *s, const VAPictureParameterBufferH264 *pp, const struct slice *in) {
    const VASliceParameterBufferH264 *sp = in->param;
    uint8_t *raw = s->scratch, *made = s->scratch + in->size + 64;
    size_t n = unescape(raw, in->data, in->size);
    if (n < 2) return 0;
    struct reader r = {.at = raw, .size = n, .bits = 8};
    struct writer w = writer_on(made, n + 64);
    int idr = (raw[0] & 31) == NAL_IDR;
    put_ue(&w, get_ue(&r));
    uint32_t type = get_ue(&r);
    put_ue(&w, type);
    get_ue(&r);
    put_ue(&w, 0);
    int frame_bits = pp->seq_fields.bits.log2_max_frame_num_minus4 + 4;
    put(&w, get(&r, frame_bits), frame_bits);
    int field = 0;
    if (!pp->seq_fields.bits.frame_mbs_only_flag) {
        field = (int) get(&r, 1);
        put(&w, field, 1);
        if (field) put(&w, get(&r, 1), 1);
    }
    if (idr) put_ue(&w, get_ue(&r));
    int pair = pp->pic_fields.bits.pic_order_present_flag && !field;
    if (own_counts(pp)) {
        if (!pp->seq_fields.bits.delta_pic_order_always_zero_flag) {
            get_se(&r);
            if (pair) get_se(&r);
        }
        int bottom = (pp->CurrPic.flags & VA_PICTURE_H264_BOTTOM_FIELD) != 0;
        put(&w, (uint32_t) (bottom ? pp->CurrPic.BottomFieldOrderCnt : pp->CurrPic.TopFieldOrderCnt) & 0xffff, 16);
        if (!field) put_se(&w, pp->CurrPic.BottomFieldOrderCnt - pp->CurrPic.TopFieldOrderCnt);
    } else if (pp->seq_fields.bits.pic_order_cnt_type == 0) {
        int count_bits = pp->seq_fields.bits.log2_max_pic_order_cnt_lsb_minus4 + 4;
        put(&w, get(&r, count_bits), count_bits);
        if (pair) put_se(&w, get_se(&r));
    }
    if (pp->pic_fields.bits.redundant_pic_cnt_present_flag) put_ue(&w, get_ue(&r));
    int kind = (int) type % 5;
    if (kind == B_SLICE) put(&w, get(&r, 1), 1);
    if (kind == P_SLICE || kind == SP_SLICE || kind == B_SLICE) {
        if (get(&r, 1)) {
            get_ue(&r);
            if (kind == B_SLICE) get_ue(&r);
        }
        put(&w, 1, 1);
        put_ue(&w, sp->num_ref_idx_l0_active_minus1);
        if (kind == B_SLICE) put_ue(&w, sp->num_ref_idx_l1_active_minus1);
    }
    if (pp->pic_fields.bits.entropy_coding_mode_flag) {
        size_t end = sp->slice_data_bit_offset;
        if (end < r.bits || end > n * 8) return 0;
        copy_bits(&w, &r, end);
        while (w.bits & 7) put(&w, 1, 1);
        r.bits = (r.bits + 7) & ~(size_t) 7;
        copy_bits(&w, &r, n * 8);
    } else {
        copy_bits(&w, &r, stop_bit(raw, n));
        while (w.bits & 7) put(&w, 0, 1);
    }
    return nal(s->out + s->size, s->cap - s->size, raw, 1, &w);
}

int h264_unit(struct stream *s, const struct picture *p) {
    const VAPictureParameterBufferH264 *pp = p->pic;
    if (!pp || pp->seq_fields.bits.chroma_format_idc != 1) return 0;
    size_t n;
    if (!p->second_field) {
        size_t first = sps(s->out, s->cap, p, pp), second = first ? pps(s->out + first, s->cap - first, p, pp) : 0;
        if (!second) return 0;
        s->size = first + second;
        settle_headers(s->out, &s->size, s->known, &s->known_size, KNOWN_ROOM, (p->slices[0].data[0] & 31) == NAL_IDR);
    }
    for (int i = 0; i < p->slice_count; i++) {
        n = slice(s, pp, &p->slices[i]);
        if (!n) return 0;
        s->size += n;
    }
    return 1;
}
