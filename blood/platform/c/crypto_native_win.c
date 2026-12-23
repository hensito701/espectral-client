#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN 1
#endif
#ifndef NOMINMAX
#define NOMINMAX 1
#endif
#ifndef UNICODE
#define UNICODE 1
#endif
#ifndef _UNICODE
#define _UNICODE 1
#endif

#include <stddef.h>
#include <stdint.h>
#include <stdlib.h>

#include <windows.h>
#include <bcrypt.h>

#define ESPECTRAL_NT_SUCCESS(st) (((NTSTATUS)(st)) >= 0)

static INIT_ONCE g_sha256_once = INIT_ONCE_STATIC_INIT;
static BCRYPT_ALG_HANDLE g_sha256_alg = NULL;
static DWORD g_sha256_obj_len = 0u;

static BOOL CALLBACK init_sha256_once(PINIT_ONCE init_once, PVOID param, PVOID *ctx) {
    (void)init_once;
    (void)param;
    (void)ctx;

    BCRYPT_ALG_HANDLE alg = NULL;
    if (!ESPECTRAL_NT_SUCCESS(BCryptOpenAlgorithmProvider(&alg, BCRYPT_SHA256_ALGORITHM, NULL, 0u))) {
        return TRUE;
    }

    DWORD obj_len = 0u;
    ULONG got = 0u;
    NTSTATUS st = BCryptGetProperty(
        alg,
        BCRYPT_OBJECT_LENGTH,
        (PUCHAR)&obj_len,
        (ULONG)sizeof(obj_len),
        &got,
        0u
    );
    if (!ESPECTRAL_NT_SUCCESS(st) || obj_len == 0u || obj_len > 1048576u) {
        (void)BCryptCloseAlgorithmProvider(alg, 0u);
        return TRUE;
    }

    g_sha256_alg = alg;
    g_sha256_obj_len = obj_len;
    return TRUE;
}

static int ensure_sha256_alg(void) {
    (void)InitOnceExecuteOnce(&g_sha256_once, init_sha256_once, NULL, NULL);
    return g_sha256_alg != NULL;
}

int32_t espectral_crypto_sha256(
    const uint8_t *data_ptr,
    size_t data_len,
    uint8_t *out_ptr,
    size_t out_len
) {
    if (out_ptr == NULL || out_len < 32u || (data_len > 0u && data_ptr == NULL)) {
        return -1;
    }
    if (!ensure_sha256_alg()) {
        return -2;
    }

    uint8_t stack_obj[1024];
    uint8_t *heap_obj = NULL;
    uint8_t *hash_obj = stack_obj;
    if (g_sha256_obj_len > (DWORD)sizeof(stack_obj)) {
        heap_obj = (uint8_t *)malloc((size_t)g_sha256_obj_len);
        if (heap_obj == NULL) {
            return -3;
        }
        hash_obj = heap_obj;
    }

    BCRYPT_HASH_HANDLE hHash = NULL;
    int32_t result = -3;
    NTSTATUS st = BCryptCreateHash(
        g_sha256_alg,
        &hHash,
        hash_obj,
        g_sha256_obj_len,
        NULL,
        0u,
        0u
    );
    if (!ESPECTRAL_NT_SUCCESS(st) || hHash == NULL) {
        free(heap_obj);
        return -3;
    }

    size_t off = 0u;
    int hash_ok = 1;
    while (off < data_len) {
        size_t rem = data_len - off;
        ULONG chunk = (rem > 0x40000000u) ? 0x40000000u : (ULONG)rem;
        st = BCryptHashData(hHash, (PUCHAR)(uintptr_t)(data_ptr + off), chunk, 0u);
        if (!ESPECTRAL_NT_SUCCESS(st)) {
            hash_ok = 0;
            break;
        }
        off += (size_t)chunk;
    }

    if (hash_ok) {
        st = BCryptFinishHash(hHash, out_ptr, 32u, 0u);
        if (ESPECTRAL_NT_SUCCESS(st)) {
            result = 0;
        }
    }

    (void)BCryptDestroyHash(hHash);
    free(heap_obj);
    return result;
}

int32_t espectral_crypto_blake2b512(
    const uint8_t *data_ptr,
    size_t data_len,
    uint8_t *out_ptr,
    size_t out_len
) {
    (void)data_ptr;
    (void)data_len;
    (void)out_ptr;
    (void)out_len;
    // Standard Windows 10/11 CNG does not ship BLAKE2b-512.
    return -2;
}

int32_t espectral_crypto_ed25519_verify(
    const uint8_t *pk_ptr,
    size_t pk_len,
    const uint8_t *msg_ptr,
    size_t msg_len,
    const uint8_t *sig_ptr,
    size_t sig_len
) {
    (void)pk_ptr;
    (void)pk_len;
    (void)msg_ptr;
    (void)msg_len;
    (void)sig_ptr;
    (void)sig_len;
    // Standard Windows 10/11 CNG does not ship Ed25519 verification.
    return -2;
}
