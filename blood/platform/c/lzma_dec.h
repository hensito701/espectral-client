#ifndef ESPECTRAL_LZMA_DEC_H
#define ESPECTRAL_LZMA_DEC_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define ESPECTRAL_LZMA_OK                 0
#define ESPECTRAL_LZMA_ERR_INVALID_PROPS -1
#define ESPECTRAL_LZMA_ERR_INVALID_DICT  -2
#define ESPECTRAL_LZMA_ERR_DST_TOO_SMALL -3
#define ESPECTRAL_LZMA_ERR_BAD_HEADER    -4
#define ESPECTRAL_LZMA_ERR_OVERFLOW      -5
#define ESPECTRAL_LZMA_ERR_OOM           -6
#define ESPECTRAL_LZMA_ERR_CORRUPT       -7
#define ESPECTRAL_LZMA_ERR_TRUNCATED     -8

#define ESPECTRAL_LZMA_DICT_MIN (4096u)
#define ESPECTRAL_LZMA_DICT_MAX (64u * 1024u * 1024u)

// Decode a raw LZMA1 stream (starting at the 5-byte range coder header, with
// explicit `props_byte` and `dict_size`), skipping `skip_bytes` of decompressed
// output using only a rolling `dict_size` circular buffer, and writing exactly
// `take_bytes` into `dst_ptr[0..take_bytes]`.
//
// Returns ESPECTRAL_LZMA_OK (0) on success or a negative error code on failure.
int32_t espectral_lzma1_extract_slice(
    const uint8_t *src_ptr,
    size_t src_len,
    uint8_t props_byte,
    uint32_t dict_size,
    uint64_t skip_bytes,
    uint64_t take_bytes,
    uint8_t *dst_ptr,
    size_t dst_len
);

#ifdef __cplusplus
}
#endif

#endif // ESPECTRAL_LZMA_DEC_H
