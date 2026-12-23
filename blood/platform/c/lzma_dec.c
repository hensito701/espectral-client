#include "lzma_dec.h"

#include <stdlib.h>
#include <string.h>

// Standard public-domain LZMA1 constants.
#define LZMA_TOP_VALUE          (1u << 24)
#define LZMA_BIT_MODEL_BITS     11u
#define LZMA_BIT_MODEL_TOTAL    (1u << LZMA_BIT_MODEL_BITS)
#define LZMA_PROB_INIT          (LZMA_BIT_MODEL_TOTAL >> 1)
#define LZMA_NUM_MOVE_BITS      5u

#define LZMA_NUM_STATES         12u
#define LZMA_NUM_POS_BITS_MAX   4u
#define LZMA_NUM_POS_STATES_MAX (1u << LZMA_NUM_POS_BITS_MAX)

#define LZMA_LEN_LOW_BITS       3u
#define LZMA_LEN_MID_BITS       3u
#define LZMA_LEN_HIGH_BITS      8u
#define LZMA_LEN_LOW_SYMS       (1u << LZMA_LEN_LOW_BITS)
#define LZMA_LEN_MID_SYMS       (1u << LZMA_LEN_MID_BITS)
#define LZMA_LEN_HIGH_SYMS      (1u << LZMA_LEN_HIGH_BITS)

#define LZMA_NUM_LEN_TO_POS     4u
#define LZMA_POS_SLOT_BITS      6u
#define LZMA_POS_SLOTS          (1u << LZMA_POS_SLOT_BITS)
#define LZMA_START_POS_MODEL    4u
#define LZMA_END_POS_MODEL      14u
#define LZMA_NUM_FULL_DISTS     (1u << (LZMA_END_POS_MODEL >> 1))
#define LZMA_POS_DECODERS_LEN   (LZMA_NUM_FULL_DISTS - LZMA_END_POS_MODEL + 1u)
#define LZMA_ALIGN_BITS         4u
#define LZMA_ALIGN_TABLE_SIZE   (1u << LZMA_ALIGN_BITS)

#define LZMA_MATCH_MIN_LEN      2u
#define LZMA_EOS_DIST           0xFFFFFFFFu

typedef struct {
    const uint8_t *src;
    size_t len;
    size_t pos;
    uint32_t range;
    uint32_t code;
    int truncated;
} LzmaRangeDec;

typedef struct {
    uint16_t choice;
    uint16_t choice2;
    uint16_t low[LZMA_NUM_POS_STATES_MAX][LZMA_LEN_LOW_SYMS];
    uint16_t mid[LZMA_NUM_POS_STATES_MAX][LZMA_LEN_MID_SYMS];
    uint16_t high[LZMA_LEN_HIGH_SYMS];
} LzmaLenDec;

static void init_probs(uint16_t *probs, size_t count) {
    for (size_t i = 0; i < count; ++i) {
        probs[i] = (uint16_t)LZMA_PROB_INIT;
    }
}

static void init_len_dec(LzmaLenDec *ld) {
    ld->choice = (uint16_t)LZMA_PROB_INIT;
    ld->choice2 = (uint16_t)LZMA_PROB_INIT;
    init_probs(&ld->low[0][0], LZMA_NUM_POS_STATES_MAX * LZMA_LEN_LOW_SYMS);
    init_probs(&ld->mid[0][0], LZMA_NUM_POS_STATES_MAX * LZMA_LEN_MID_SYMS);
    init_probs(ld->high, LZMA_LEN_HIGH_SYMS);
}

static inline int rc_normalize(LzmaRangeDec *rc) {
    if (rc->range < LZMA_TOP_VALUE) {
        if (rc->pos >= rc->len) {
            rc->truncated = 1;
            return 0;
        }
        rc->range <<= 8;
        rc->code = (rc->code << 8) | (uint32_t)rc->src[rc->pos++];
    }
    return 1;
}

static inline uint32_t rc_decode_bit(LzmaRangeDec *rc, uint16_t *prob) {
    if (!rc_normalize(rc)) {
        return 0;
    }
    uint32_t p = (uint32_t)(*prob);
    uint32_t bound = (rc->range >> LZMA_BIT_MODEL_BITS) * p;
    if (rc->code < bound) {
        rc->range = bound;
        *prob = (uint16_t)(p + ((LZMA_BIT_MODEL_TOTAL - p) >> LZMA_NUM_MOVE_BITS));
        return 0;
    }
    rc->range -= bound;
    rc->code -= bound;
    *prob = (uint16_t)(p - (p >> LZMA_NUM_MOVE_BITS));
    return 1;
}

static inline uint32_t rc_decode_bit_tree(LzmaRangeDec *rc, uint16_t *probs, uint32_t num_bits) {
    uint32_t m = 1u;
    for (uint32_t i = 0; i < num_bits; ++i) {
        m = (m << 1) | rc_decode_bit(rc, &probs[m]);
    }
    return m - (1u << num_bits);
}

static inline uint32_t rc_decode_bit_tree_reverse(LzmaRangeDec *rc, uint16_t *probs, uint32_t num_bits) {
    uint32_t m = 1u;
    uint32_t symbol = 0u;
    for (uint32_t i = 0; i < num_bits; ++i) {
        uint32_t bit = rc_decode_bit(rc, &probs[m]);
        m = (m << 1) | bit;
        symbol |= (bit << i);
    }
    return symbol;
}

static inline uint32_t rc_decode_direct_bits(LzmaRangeDec *rc, uint32_t num_bits) {
    uint32_t res = 0u;
    for (uint32_t i = 0; i < num_bits; ++i) {
        if (!rc_normalize(rc)) {
            return 0u;
        }
        rc->range >>= 1;
        res <<= 1;
        if (rc->code >= rc->range) {
            rc->code -= rc->range;
            res |= 1u;
        }
    }
    return res;
}

static uint32_t decode_len(LzmaLenDec *ld, LzmaRangeDec *rc, uint32_t pos_state) {
    if (rc_decode_bit(rc, &ld->choice) == 0u) {
        return rc_decode_bit_tree(rc, ld->low[pos_state], LZMA_LEN_LOW_BITS);
    }
    if (rc_decode_bit(rc, &ld->choice2) == 0u) {
        return LZMA_LEN_LOW_SYMS + rc_decode_bit_tree(rc, ld->mid[pos_state], LZMA_LEN_MID_BITS);
    }
    return LZMA_LEN_LOW_SYMS + LZMA_LEN_MID_SYMS + rc_decode_bit_tree(rc, ld->high, LZMA_LEN_HIGH_BITS);
}

int32_t espectral_lzma1_extract_slice(
    const uint8_t *src_ptr,
    size_t src_len,
    uint8_t props_byte,
    uint32_t dict_size,
    uint64_t skip_bytes,
    uint64_t take_bytes,
    uint8_t *dst_ptr,
    size_t dst_len
) {
    if (props_byte > 224u) {
        return ESPECTRAL_LZMA_ERR_INVALID_PROPS;
    }
    if (dict_size < ESPECTRAL_LZMA_DICT_MIN || dict_size > ESPECTRAL_LZMA_DICT_MAX) {
        return ESPECTRAL_LZMA_ERR_INVALID_DICT;
    }
    if (take_bytes > (uint64_t)dst_len || (take_bytes > 0u && dst_ptr == NULL)) {
        return ESPECTRAL_LZMA_ERR_DST_TOO_SMALL;
    }
    if (src_ptr == NULL || src_len < 5u || src_ptr[0] != 0u) {
        return ESPECTRAL_LZMA_ERR_BAD_HEADER;
    }
    if (skip_bytes > UINT64_MAX - take_bytes) {
        return ESPECTRAL_LZMA_ERR_OVERFLOW;
    }

    const uint64_t total_needed = skip_bytes + take_bytes;
    if (total_needed == 0u) {
        return ESPECTRAL_LZMA_OK;
    }

    const uint32_t lc = (uint32_t)(props_byte % 9u);
    const uint32_t rem = (uint32_t)(props_byte / 9u);
    const uint32_t lp = rem % 5u;
    const uint32_t pb = rem / 5u;
    const uint32_t pos_state_mask = (1u << pb) - 1u;
    const uint32_t lp_mask = (1u << lp) - 1u;

    const size_t lit_prob_count = (size_t)0x300u << (lc + lp);
    uint16_t *lit_probs = (uint16_t *)malloc(lit_prob_count * sizeof(uint16_t));
    uint8_t *dict = (uint8_t *)malloc((size_t)dict_size);
    if (lit_probs == NULL || dict == NULL) {
        free(lit_probs);
        free(dict);
        return ESPECTRAL_LZMA_ERR_OOM;
    }

    init_probs(lit_probs, lit_prob_count);

    uint16_t is_match[LZMA_NUM_STATES][LZMA_NUM_POS_STATES_MAX];
    uint16_t is_rep[LZMA_NUM_STATES];
    uint16_t is_rep_g0[LZMA_NUM_STATES];
    uint16_t is_rep_g1[LZMA_NUM_STATES];
    uint16_t is_rep_g2[LZMA_NUM_STATES];
    uint16_t is_rep0_long[LZMA_NUM_STATES][LZMA_NUM_POS_STATES_MAX];
    uint16_t pos_slot[LZMA_NUM_LEN_TO_POS][LZMA_POS_SLOTS];
    uint16_t pos_decoders[LZMA_POS_DECODERS_LEN];
    uint16_t align_probs[LZMA_ALIGN_TABLE_SIZE];
    LzmaLenDec len_dec;
    LzmaLenDec rep_len_dec;

    init_probs(&is_match[0][0], LZMA_NUM_STATES * LZMA_NUM_POS_STATES_MAX);
    init_probs(is_rep, LZMA_NUM_STATES);
    init_probs(is_rep_g0, LZMA_NUM_STATES);
    init_probs(is_rep_g1, LZMA_NUM_STATES);
    init_probs(is_rep_g2, LZMA_NUM_STATES);
    init_probs(&is_rep0_long[0][0], LZMA_NUM_STATES * LZMA_NUM_POS_STATES_MAX);
    init_probs(&pos_slot[0][0], LZMA_NUM_LEN_TO_POS * LZMA_POS_SLOTS);
    init_probs(pos_decoders, LZMA_POS_DECODERS_LEN);
    init_probs(align_probs, LZMA_ALIGN_TABLE_SIZE);
    init_len_dec(&len_dec);
    init_len_dec(&rep_len_dec);

    LzmaRangeDec rc;
    rc.src = src_ptr;
    rc.len = src_len;
    rc.pos = 5u;
    rc.range = 0xFFFFFFFFu;
    rc.code =
        ((uint32_t)src_ptr[1] << 24) |
        ((uint32_t)src_ptr[2] << 16) |
        ((uint32_t)src_ptr[3] << 8) |
        (uint32_t)src_ptr[4];
    rc.truncated = 0;

    uint32_t state = 0u;
    uint32_t rep0 = 0u;
    uint32_t rep1 = 0u;
    uint32_t rep2 = 0u;
    uint32_t rep3 = 0u;

    size_t dict_pos = 0u;
    uint64_t produced = 0u;
    int32_t result = ESPECTRAL_LZMA_OK;

    while (produced < total_needed) {
        const uint32_t pos_state = (uint32_t)(produced & (uint64_t)pos_state_mask);

        if (rc_decode_bit(&rc, &is_match[state][pos_state]) == 0u) {
            // Literal byte.
            const uint8_t prev_byte = (produced == 0u)
                ? 0u
                : dict[(dict_pos == 0u ? (size_t)dict_size : dict_pos) - 1u];
            const uint32_t lit_state =
                (((uint32_t)(produced & (uint64_t)lp_mask)) << lc) +
                ((uint32_t)prev_byte >> (8u - lc));
            uint16_t *probs = &lit_probs[(size_t)lit_state * 0x300u];

            uint32_t symbol = 1u;
            if (state >= 7u) {
                if ((uint64_t)rep0 >= produced || rep0 >= dict_size) {
                    result = ESPECTRAL_LZMA_ERR_CORRUPT;
                    break;
                }
                const size_t mb_pos = (dict_pos > (size_t)rep0)
                    ? (dict_pos - 1u - (size_t)rep0)
                    : (dict_pos + (size_t)dict_size - 1u - (size_t)rep0);
                uint32_t match_byte = (uint32_t)dict[mb_pos];
                do {
                    match_byte <<= 1;
                    const uint32_t match_bit = match_byte & 0x100u;
                    const uint32_t bit = rc_decode_bit(&rc, &probs[0x100u + match_bit + symbol]);
                    symbol = (symbol << 1) | bit;
                    if ((match_bit != 0u) != (bit != 0u)) {
                        while (symbol < 0x100u) {
                            symbol = (symbol << 1) | rc_decode_bit(&rc, &probs[symbol]);
                        }
                        break;
                    }
                } while (symbol < 0x100u);
            } else {
                do {
                    symbol = (symbol << 1) | rc_decode_bit(&rc, &probs[symbol]);
                } while (symbol < 0x100u);
            }

            if (rc.truncated) {
                result = ESPECTRAL_LZMA_ERR_TRUNCATED;
                break;
            }

            const uint8_t out_byte = (uint8_t)(symbol & 0xFFu);
            dict[dict_pos] = out_byte;
            if (++dict_pos == (size_t)dict_size) {
                dict_pos = 0u;
            }
            if (produced >= skip_bytes) {
                dst_ptr[produced - skip_bytes] = out_byte;
            }
            produced++;

            if (state < 4u) {
                state = 0u;
            } else if (state < 10u) {
                state -= 3u;
            } else {
                state -= 6u;
            }
            continue;
        }

        // Match or repeated match.
        uint32_t match_len = 0u;
        if (rc_decode_bit(&rc, &is_rep[state]) == 1u) {
            if (rc_decode_bit(&rc, &is_rep_g0[state]) == 0u) {
                if (rc_decode_bit(&rc, &is_rep0_long[state][pos_state]) == 0u) {
                    // ShortRep (1 byte at rep0).
                    state = (state < 7u) ? 9u : 11u;
                    match_len = 1u;
                }
            } else {
                uint32_t dist;
                if (rc_decode_bit(&rc, &is_rep_g1[state]) == 0u) {
                    dist = rep1;
                } else {
                    if (rc_decode_bit(&rc, &is_rep_g2[state]) == 0u) {
                        dist = rep2;
                    } else {
                        dist = rep3;
                        rep3 = rep2;
                    }
                    rep2 = rep1;
                }
                rep1 = rep0;
                rep0 = dist;
            }
            if (match_len == 0u) {
                match_len = LZMA_MATCH_MIN_LEN + decode_len(&rep_len_dec, &rc, pos_state);
                state = (state < 7u) ? 8u : 11u;
            }
        } else {
            // Normal match.
            rep3 = rep2;
            rep2 = rep1;
            rep1 = rep0;
            const uint32_t raw_len = decode_len(&len_dec, &rc, pos_state);
            match_len = LZMA_MATCH_MIN_LEN + raw_len;
            state = (state < 7u) ? 7u : 10u;

            const uint32_t len_state = (raw_len < LZMA_NUM_LEN_TO_POS)
                ? raw_len
                : (LZMA_NUM_LEN_TO_POS - 1u);
            const uint32_t slot = rc_decode_bit_tree(&rc, pos_slot[len_state], LZMA_POS_SLOT_BITS);

            if (slot < LZMA_START_POS_MODEL) {
                rep0 = slot;
            } else {
                const uint32_t num_direct_bits = (slot >> 1) - 1u;
                uint32_t dist = (2u | (slot & 1u)) << num_direct_bits;
                if (slot < LZMA_END_POS_MODEL) {
                    dist += rc_decode_bit_tree_reverse(
                        &rc,
                        &pos_decoders[dist - slot],
                        num_direct_bits
                    );
                } else {
                    dist += rc_decode_direct_bits(&rc, num_direct_bits - LZMA_ALIGN_BITS) << LZMA_ALIGN_BITS;
                    dist += rc_decode_bit_tree_reverse(&rc, align_probs, LZMA_ALIGN_BITS);
                    if (dist == LZMA_EOS_DIST) {
                        // Stream signaled end-of-stream before producing `total_needed`.
                        result = ESPECTRAL_LZMA_ERR_CORRUPT;
                        break;
                    }
                }
                rep0 = dist;
            }
        }

        if (rc.truncated) {
            result = ESPECTRAL_LZMA_ERR_TRUNCATED;
            break;
        }
        if ((uint64_t)rep0 >= produced || rep0 >= dict_size) {
            result = ESPECTRAL_LZMA_ERR_CORRUPT;
            break;
        }

        size_t copy_pos = (dict_pos > (size_t)rep0)
            ? (dict_pos - 1u - (size_t)rep0)
            : (dict_pos + (size_t)dict_size - 1u - (size_t)rep0);

        const uint64_t remaining = total_needed - produced;
        const uint32_t emit_len = ((uint64_t)match_len > remaining)
            ? (uint32_t)remaining
            : match_len;

        for (uint32_t i = 0u; i < emit_len; ++i) {
            const uint8_t b = dict[copy_pos];
            if (++copy_pos == (size_t)dict_size) {
                copy_pos = 0u;
            }
            dict[dict_pos] = b;
            if (++dict_pos == (size_t)dict_size) {
                dict_pos = 0u;
            }
            if (produced >= skip_bytes) {
                dst_ptr[produced - skip_bytes] = b;
            }
            produced++;
        }
    }

    free(lit_probs);
    free(dict);
    return result;
}
