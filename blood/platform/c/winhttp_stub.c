#include <stddef.h>
#include <stdint.h>

int32_t espectral_winhttp_available(void) {
    return 0;
}

uint64_t espectral_winhttp_request(
    const uint8_t *method_ptr, size_t method_len,
    const uint8_t *url_ptr, size_t url_len,
    const uint8_t *headers_ptr, size_t headers_len,
    const uint8_t *body_ptr, size_t body_len,
    uint32_t timeout_ms,
    uint64_t max_bytes
) {
    (void)method_ptr;
    (void)method_len;
    (void)url_ptr;
    (void)url_len;
    (void)headers_ptr;
    (void)headers_len;
    (void)body_ptr;
    (void)body_len;
    (void)timeout_ms;
    (void)max_bytes;
    return 0;
}

int32_t espectral_winhttp_ok(uint64_t h) {
    (void)h;
    return 0;
}

uint32_t espectral_winhttp_status(uint64_t h) {
    (void)h;
    return 0;
}

uint32_t espectral_winhttp_win32_err(uint64_t h) {
    (void)h;
    return 0;
}

uint64_t espectral_winhttp_body_len(uint64_t h) {
    (void)h;
    return 0;
}

uint64_t espectral_winhttp_copy_body(uint64_t h, uint8_t *dst_ptr, size_t dst_len) {
    (void)h;
    (void)dst_ptr;
    (void)dst_len;
    return 0;
}

uint64_t espectral_winhttp_retry_after_len(uint64_t h) {
    (void)h;
    return 0;
}

uint64_t espectral_winhttp_copy_retry_after(uint64_t h, uint8_t *dst_ptr, size_t dst_len) {
    (void)h;
    (void)dst_ptr;
    (void)dst_len;
    return 0;
}

uint64_t espectral_winhttp_error_len(uint64_t h) {
    (void)h;
    return 0;
}

uint64_t espectral_winhttp_copy_error(uint64_t h, uint8_t *dst_ptr, size_t dst_len) {
    (void)h;
    (void)dst_ptr;
    (void)dst_len;
    return 0;
}

void espectral_winhttp_free(uint64_t h) {
    (void)h;
}
