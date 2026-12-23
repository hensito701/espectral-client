#if !defined(__APPLE__) && !defined(_POSIX_C_SOURCE)
#define _POSIX_C_SOURCE 200809L
#endif

#include <dlfcn.h>
#include <pthread.h>
#include <stddef.h>
#include <stdint.h>
#include <string.h>

// Minimal opaque OpenSSL EVP ABI declarations (zero <openssl/evp.h> dependency).
typedef struct evp_md_st EVP_MD;
typedef struct evp_md_ctx_st EVP_MD_CTX;
typedef struct evp_pkey_st EVP_PKEY;
typedef struct evp_pkey_ctx_st EVP_PKEY_CTX;
typedef struct engine_st ENGINE;

#define ESPECTRAL_EVP_PKEY_ED25519 1087

typedef int (*fn_EVP_Digest)(
    const void *data,
    size_t count,
    unsigned char *md,
    unsigned int *size,
    const EVP_MD *type,
    ENGINE *impl
);
typedef const EVP_MD *(*fn_EVP_sha256)(void);
typedef const EVP_MD *(*fn_EVP_blake2b512)(void);
typedef EVP_MD_CTX *(*fn_EVP_MD_CTX_new)(void);
typedef void (*fn_EVP_MD_CTX_free)(EVP_MD_CTX *ctx);
typedef EVP_PKEY *(*fn_EVP_PKEY_new_raw_public_key)(
    int type,
    ENGINE *e,
    const unsigned char *pub,
    size_t len
);
typedef void (*fn_EVP_PKEY_free)(EVP_PKEY *pkey);
typedef int (*fn_EVP_DigestVerifyInit)(
    EVP_MD_CTX *ctx,
    EVP_PKEY_CTX **pctx,
    const EVP_MD *type,
    ENGINE *e,
    EVP_PKEY *pkey
);
typedef int (*fn_EVP_DigestVerify)(
    EVP_MD_CTX *ctx,
    const unsigned char *sigret,
    size_t siglen,
    const unsigned char *tbs,
    size_t tbslen
);

typedef struct {
    int loaded;
    void *dl_handle;
    fn_EVP_Digest evp_digest;
    fn_EVP_sha256 evp_sha256;
    fn_EVP_blake2b512 evp_blake2b512;
    fn_EVP_MD_CTX_new evp_md_ctx_new;
    fn_EVP_MD_CTX_free evp_md_ctx_free;
    fn_EVP_PKEY_new_raw_public_key evp_pkey_new_raw_public_key;
    fn_EVP_PKEY_free evp_pkey_free;
    fn_EVP_DigestVerifyInit evp_digest_verify_init;
    fn_EVP_DigestVerify evp_digest_verify;
} OpenSslApi;

static pthread_once_t g_crypto_once = PTHREAD_ONCE_INIT;
static OpenSslApi g_crypto;

static int load_sym(void *handle, const char *name, void *out_fn_ptr) {
    void *sym = dlsym(handle, name);
    if (sym == NULL) {
        return 0;
    }
    memcpy(out_fn_ptr, &sym, sizeof(sym));
    return 1;
}

static void crypto_init_once(void) {
#if defined(__APPLE__)
    static const char *const k_candidates[] = {
        "libcrypto.3.dylib",
        "libcrypto.1.1.dylib",
        "libcrypto.dylib",
        NULL
    };
#else
    static const char *const k_candidates[] = {
        "libcrypto.so.3",
        "libcrypto.so.1.1",
        "libcrypto.so",
        NULL
    };
#endif

    void *handle = NULL;
    for (size_t i = 0; k_candidates[i] != NULL; ++i) {
        handle = dlopen(k_candidates[i], RTLD_LAZY | RTLD_LOCAL);
        if (handle != NULL) {
            break;
        }
    }
    if (handle == NULL) {
        return;
    }

    OpenSslApi api;
    memset(&api, 0, sizeof(api));
    api.dl_handle = handle;

    (void)load_sym(handle, "EVP_Digest", &api.evp_digest);
    (void)load_sym(handle, "EVP_sha256", &api.evp_sha256);
    (void)load_sym(handle, "EVP_blake2b512", &api.evp_blake2b512);
    (void)load_sym(handle, "EVP_MD_CTX_new", &api.evp_md_ctx_new);
    (void)load_sym(handle, "EVP_MD_CTX_free", &api.evp_md_ctx_free);
    (void)load_sym(handle, "EVP_PKEY_new_raw_public_key", &api.evp_pkey_new_raw_public_key);
    (void)load_sym(handle, "EVP_PKEY_free", &api.evp_pkey_free);
    (void)load_sym(handle, "EVP_DigestVerifyInit", &api.evp_digest_verify_init);
    (void)load_sym(handle, "EVP_DigestVerify", &api.evp_digest_verify);

    if (api.evp_digest == NULL && api.evp_pkey_new_raw_public_key == NULL) {
        dlclose(handle);
        return;
    }

    api.loaded = 1;
    g_crypto = api;
}

static int ensure_crypto_loaded(void) {
    (void)pthread_once(&g_crypto_once, crypto_init_once);
    return g_crypto.loaded;
}

int32_t espectral_crypto_sha256(
    const uint8_t *data_ptr,
    size_t data_len,
    uint8_t *out_ptr,
    size_t out_len
) {
    if (!ensure_crypto_loaded() || g_crypto.evp_digest == NULL || g_crypto.evp_sha256 == NULL) {
        return -2;
    }
    if (out_ptr == NULL || out_len < 32u || (data_len > 0u && data_ptr == NULL)) {
        return -1;
    }
    const EVP_MD *md = g_crypto.evp_sha256();
    if (md == NULL) {
        return -2;
    }
    static const uint8_t k_empty = 0u;
    const void *src = (data_len > 0u) ? (const void *)data_ptr : (const void *)&k_empty;
    unsigned int out_sz = 0u;
    if (g_crypto.evp_digest(src, data_len, out_ptr, &out_sz, md, NULL) != 1 || out_sz != 32u) {
        return -3;
    }
    return 0;
}

int32_t espectral_crypto_blake2b512(
    const uint8_t *data_ptr,
    size_t data_len,
    uint8_t *out_ptr,
    size_t out_len
) {
    if (!ensure_crypto_loaded() || g_crypto.evp_digest == NULL || g_crypto.evp_blake2b512 == NULL) {
        return -2;
    }
    if (out_ptr == NULL || out_len < 64u || (data_len > 0u && data_ptr == NULL)) {
        return -1;
    }
    const EVP_MD *md = g_crypto.evp_blake2b512();
    if (md == NULL) {
        return -2;
    }
    static const uint8_t k_empty = 0u;
    const void *src = (data_len > 0u) ? (const void *)data_ptr : (const void *)&k_empty;
    unsigned int out_sz = 0u;
    if (g_crypto.evp_digest(src, data_len, out_ptr, &out_sz, md, NULL) != 1 || out_sz != 64u) {
        return -3;
    }
    return 0;
}

int32_t espectral_crypto_ed25519_verify(
    const uint8_t *pk_ptr,
    size_t pk_len,
    const uint8_t *msg_ptr,
    size_t msg_len,
    const uint8_t *sig_ptr,
    size_t sig_len
) {
    if (!ensure_crypto_loaded() ||
        g_crypto.evp_md_ctx_new == NULL ||
        g_crypto.evp_md_ctx_free == NULL ||
        g_crypto.evp_pkey_new_raw_public_key == NULL ||
        g_crypto.evp_pkey_free == NULL ||
        g_crypto.evp_digest_verify_init == NULL ||
        g_crypto.evp_digest_verify == NULL) {
        return -2;
    }
    if (pk_ptr == NULL || pk_len != 32u ||
        sig_ptr == NULL || sig_len != 64u ||
        (msg_len > 0u && msg_ptr == NULL)) {
        return -1;
    }

    EVP_PKEY *pkey = g_crypto.evp_pkey_new_raw_public_key(
        ESPECTRAL_EVP_PKEY_ED25519,
        NULL,
        pk_ptr,
        32u
    );
    if (pkey == NULL) {
        return 0;
    }

    EVP_MD_CTX *ctx = g_crypto.evp_md_ctx_new();
    if (ctx == NULL) {
        g_crypto.evp_pkey_free(pkey);
        return -3;
    }

    static const uint8_t k_empty = 0u;
    const unsigned char *msg = (msg_len > 0u) ? msg_ptr : &k_empty;
    int32_t result = 0;

    if (g_crypto.evp_digest_verify_init(ctx, NULL, NULL, NULL, pkey) != 1) {
        result = -3;
    } else {
        int vrc = g_crypto.evp_digest_verify(ctx, sig_ptr, 64u, msg, msg_len);
        if (vrc == 1) {
            result = 1;
        } else {
            result = 0;
        }
    }

    g_crypto.evp_md_ctx_free(ctx);
    g_crypto.evp_pkey_free(pkey);
    return result;
}
