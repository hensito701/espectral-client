#if !defined(__APPLE__) && !defined(_POSIX_C_SOURCE)
#define _POSIX_C_SOURCE 200809L
#endif

#include <ctype.h>
#include <dlfcn.h>
#include <limits.h>
#include <pthread.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

// Minimal stable libcurl C ABI definitions (zero <curl/curl.h> dependency).
typedef void CURL;
typedef int CURLcode;
typedef int64_t curl_off_t;

struct curl_slist {
    char *data;
    struct curl_slist *next;
};

#define ESPECTRAL_CURLE_OK 0L
#define ESPECTRAL_CURL_GLOBAL_DEFAULT 3L

// CURLoption numeric constants (stable libcurl ABI).
#define ESPECTRAL_CURLOPT_WRITEDATA           10001
#define ESPECTRAL_CURLOPT_URL                 10002
#define ESPECTRAL_CURLOPT_POSTFIELDS          10015
#define ESPECTRAL_CURLOPT_USERAGENT           10018
#define ESPECTRAL_CURLOPT_HTTPHEADER          10023
#define ESPECTRAL_CURLOPT_HEADERDATA          10029
#define ESPECTRAL_CURLOPT_CUSTOMREQUEST       10036
#define ESPECTRAL_CURLOPT_ACCEPT_ENCODING     10102
#define ESPECTRAL_CURLOPT_PROTOCOLS_STR       10318
#define ESPECTRAL_CURLOPT_REDIR_PROTOCOLS_STR 10319

#define ESPECTRAL_CURLOPT_SSLVERSION          32
#define ESPECTRAL_CURLOPT_NOBODY              44
#define ESPECTRAL_CURLOPT_POST                47
#define ESPECTRAL_CURLOPT_FOLLOWLOCATION      52
#define ESPECTRAL_CURLOPT_SSL_VERIFYPEER      64
#define ESPECTRAL_CURLOPT_MAXREDIRS           68
#define ESPECTRAL_CURLOPT_HTTPGET             80
#define ESPECTRAL_CURLOPT_SSL_VERIFYHOST      81
#define ESPECTRAL_CURLOPT_NOSIGNAL            99
#define ESPECTRAL_CURLOPT_UNRESTRICTED_AUTH   105
#define ESPECTRAL_CURLOPT_TIMEOUT_MS          155
#define ESPECTRAL_CURLOPT_CONNECTTIMEOUT_MS   156
#define ESPECTRAL_CURLOPT_PROTOCOLS           181
#define ESPECTRAL_CURLOPT_REDIR_PROTOCOLS     182

#define ESPECTRAL_CURLOPT_WRITEFUNCTION       20011
#define ESPECTRAL_CURLOPT_HEADERFUNCTION      20079
#define ESPECTRAL_CURLOPT_POSTFIELDSIZE_LARGE 30120

// CURLINFO numeric constants.
#define ESPECTRAL_CURLINFO_RESPONSE_CODE      0x200002

// CURL_SSLVERSION_TLSv1_2 (6) requires TLS 1.2 or higher (TLS 1.2 + TLS 1.3).
#define ESPECTRAL_CURL_SSLVERSION_TLSv1_2     6L

// CURLPROTO bitmask constants.
#define ESPECTRAL_CURLPROTO_HTTP              1L
#define ESPECTRAL_CURLPROTO_HTTPS             2L

#define ESPECTRAL_DEFAULT_USER_AGENT          "EspectralClient/1.14.2-blood"
#define ESPECTRAL_MAX_RETRY_AFTER_BYTES       1024u

typedef CURLcode (*fn_curl_global_init)(long flags);
typedef CURL *(*fn_curl_easy_init)(void);
typedef CURLcode (*fn_curl_easy_setopt)(CURL *curl, int option, ...);
typedef CURLcode (*fn_curl_easy_perform)(CURL *curl);
typedef CURLcode (*fn_curl_easy_getinfo)(CURL *curl, int info, ...);
typedef void (*fn_curl_easy_cleanup)(CURL *curl);
typedef const char *(*fn_curl_easy_strerror)(CURLcode code);
typedef struct curl_slist *(*fn_curl_slist_append)(struct curl_slist *list, const char *str);
typedef void (*fn_curl_slist_free_all)(struct curl_slist *list);

typedef struct {
    int loaded;
    void *dl_handle;
    fn_curl_global_init global_init;
    fn_curl_easy_init easy_init;
    fn_curl_easy_setopt easy_setopt;
    fn_curl_easy_perform easy_perform;
    fn_curl_easy_getinfo easy_getinfo;
    fn_curl_easy_cleanup easy_cleanup;
    fn_curl_easy_strerror easy_strerror;
    fn_curl_slist_append slist_append;
    fn_curl_slist_free_all slist_free_all;
} CurlApi;

static pthread_once_t g_curl_once = PTHREAD_ONCE_INIT;
static CurlApi g_curl;

static int load_sym(void *handle, const char *name, void *out_fn_ptr) {
    void *sym = dlsym(handle, name);
    if (sym == NULL) {
        return 0;
    }
    memcpy(out_fn_ptr, &sym, sizeof(sym));
    return 1;
}

static void curl_init_once(void) {
#if defined(__APPLE__)
    static const char *const k_candidates[] = {
        "libcurl.4.dylib",
        "libcurl.dylib",
        NULL
    };
#else
    static const char *const k_candidates[] = {
        "libcurl.so.4",
        "libcurl.so",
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

    CurlApi api;
    memset(&api, 0, sizeof(api));
    api.dl_handle = handle;

    int ok =
        load_sym(handle, "curl_global_init", &api.global_init) &&
        load_sym(handle, "curl_easy_init", &api.easy_init) &&
        load_sym(handle, "curl_easy_setopt", &api.easy_setopt) &&
        load_sym(handle, "curl_easy_perform", &api.easy_perform) &&
        load_sym(handle, "curl_easy_getinfo", &api.easy_getinfo) &&
        load_sym(handle, "curl_easy_cleanup", &api.easy_cleanup) &&
        load_sym(handle, "curl_easy_strerror", &api.easy_strerror) &&
        load_sym(handle, "curl_slist_append", &api.slist_append) &&
        load_sym(handle, "curl_slist_free_all", &api.slist_free_all);

    if (!ok) {
        dlclose(handle);
        return;
    }

    if (api.global_init(ESPECTRAL_CURL_GLOBAL_DEFAULT) != ESPECTRAL_CURLE_OK) {
        dlclose(handle);
        return;
    }

    api.loaded = 1;
    g_curl = api;
}

static int ensure_curl_loaded(void) {
    (void)pthread_once(&g_curl_once, curl_init_once);
    return g_curl.loaded;
}

typedef struct {
    int32_t ok;
    uint32_t status;
    uint32_t win32_err;
    uint8_t *body;
    size_t body_len;
    uint8_t *retry_after;
    size_t retry_after_len;
    char *error;
    size_t error_len;
} EspectralWinHttpResult;

typedef struct {
    uint8_t *buf;
    size_t len;
    size_t cap;
    uint64_t max_bytes;
    int exceeded_max_bytes;
    int oom;
    uint8_t *retry_after;
    size_t retry_after_len;
} CurlTransferCtx;

static void set_error_text(EspectralWinHttpResult *res, uint32_t err_code, const char *msg) {
    if (res == NULL || msg == NULL) {
        return;
    }
    size_t len = strlen(msg);
    if (len == 0) {
        return;
    }
    char *copy = (char *)malloc(len);
    if (copy == NULL) {
        return;
    }
    memcpy(copy, msg, len);
    free(res->error);
    res->error = copy;
    res->error_len = len;
    res->win32_err = err_code;
}

static void set_error_fmt(EspectralWinHttpResult *res, uint32_t err_code, const char *stage, const char *detail) {
    char buf[384];
    int n;
    if (detail != NULL && detail[0] != '\0') {
        n = snprintf(buf, sizeof(buf), "curl %s failed (code=%u): %s", stage, (unsigned)err_code, detail);
    } else if (err_code != 0) {
        n = snprintf(buf, sizeof(buf), "curl %s failed (code=%u)", stage, (unsigned)err_code);
    } else {
        n = snprintf(buf, sizeof(buf), "curl %s failed", stage);
    }
    if (n <= 0) {
        return;
    }
    size_t len = (size_t)n;
    if (len >= sizeof(buf)) {
        len = sizeof(buf) - 1u;
    }
    buf[len] = '\0';
    set_error_text(res, err_code, buf);
}

static int ascii_starts_with_ci(const uint8_t *buf, size_t len, const char *prefix) {
    size_t plen = strlen(prefix);
    if (len < plen) {
        return 0;
    }
    for (size_t i = 0; i < plen; ++i) {
        int a = tolower((unsigned char)buf[i]);
        int b = tolower((unsigned char)prefix[i]);
        if (a != b) {
            return 0;
        }
    }
    return 1;
}

static int ascii_eq_ci(const char *a, size_t a_len, const char *b) {
    size_t b_len = strlen(b);
    if (a_len != b_len) {
        return 0;
    }
    for (size_t i = 0; i < a_len; ++i) {
        if (tolower((unsigned char)a[i]) != tolower((unsigned char)b[i])) {
            return 0;
        }
    }
    return 1;
}

static uint64_t copy_bytes(const uint8_t *src, size_t src_len, uint8_t *dst, size_t dst_len) {
    if (src == NULL || dst == NULL || src_len == 0 || dst_len == 0) {
        return 0;
    }
    size_t n = (src_len < dst_len) ? src_len : dst_len;
    memcpy(dst, src, n);
    return (uint64_t)n;
}

static size_t curl_write_cb(char *ptr, size_t size, size_t nmemb, void *userdata) {
    CurlTransferCtx *ctx = (CurlTransferCtx *)userdata;
    if (ctx == NULL) {
        return 0;
    }
    if (size != 0 && nmemb > SIZE_MAX / size) {
        ctx->exceeded_max_bytes = 1;
        return 0;
    }
    size_t total = size * nmemb;
    if (total == 0) {
        return 0;
    }
    if ((uint64_t)total > ctx->max_bytes || (uint64_t)ctx->len > ctx->max_bytes - (uint64_t)total) {
        ctx->exceeded_max_bytes = 1;
        return 0;
    }
    size_t need = ctx->len + total;
    if (need > ctx->cap) {
        size_t new_cap = (ctx->cap == 0) ? 4096u : ctx->cap;
        while (new_cap < need) {
            if (new_cap > SIZE_MAX / 2u) {
                new_cap = need;
                break;
            }
            new_cap *= 2u;
        }
        if ((uint64_t)new_cap > ctx->max_bytes) {
            new_cap = (size_t)ctx->max_bytes;
        }
        uint8_t *grown = (uint8_t *)realloc(ctx->buf, new_cap);
        if (grown == NULL) {
            ctx->oom = 1;
            return 0;
        }
        ctx->buf = grown;
        ctx->cap = new_cap;
    }
    memcpy(ctx->buf + ctx->len, ptr, total);
    ctx->len += total;
    return total;
}

static int parse_http_status_line(const char *line, size_t len) {
    if (len < 12 || memcmp(line, "HTTP/", 5) != 0) {
        return -1;
    }
    size_t i = 5;
    while (i < len && line[i] != ' ' && line[i] != '\t') {
        ++i;
    }
    while (i < len && (line[i] == ' ' || line[i] == '\t')) {
        ++i;
    }
    if (i + 3 > len) {
        return -1;
    }
    if (!isdigit((unsigned char)line[i]) ||
        !isdigit((unsigned char)line[i + 1]) ||
        !isdigit((unsigned char)line[i + 2])) {
        return -1;
    }
    return (line[i] - '0') * 100 + (line[i + 1] - '0') * 10 + (line[i + 2] - '0');
}

static size_t curl_header_cb(char *buffer, size_t size, size_t nitems, void *userdata) {
    CurlTransferCtx *ctx = (CurlTransferCtx *)userdata;
    if (size != 0 && nitems > SIZE_MAX / size) {
        return 0;
    }
    size_t total = size * nitems;
    if (ctx == NULL || total == 0) {
        return total;
    }

    // On a new non-1xx HTTP response status line (e.g. after following a redirect),
    // discard any body or Retry-After captured from the earlier hop.
    int status_code = parse_http_status_line(buffer, total);
    if (status_code >= 200) {
        ctx->len = 0;
        free(ctx->retry_after);
        ctx->retry_after = NULL;
        ctx->retry_after_len = 0;
        return total;
    }

    // Capture `Retry-After:` (case-insensitive).
    static const char k_ra[] = "retry-after:";
    const size_t k_ra_len = sizeof(k_ra) - 1u;
    if (total >= k_ra_len && ascii_starts_with_ci((const uint8_t *)buffer, total, k_ra)) {
        size_t start = k_ra_len;
        size_t end = total;
        while (start < end && (buffer[start] == ' ' || buffer[start] == '\t')) {
            ++start;
        }
        while (end > start &&
               (buffer[end - 1u] == '\r' || buffer[end - 1u] == '\n' ||
                buffer[end - 1u] == ' ' || buffer[end - 1u] == '\t')) {
            --end;
        }
        size_t vlen = end - start;
        if (vlen > 0 && vlen <= ESPECTRAL_MAX_RETRY_AFTER_BYTES) {
            uint8_t *copy = (uint8_t *)malloc(vlen);
            if (copy != NULL) {
                memcpy(copy, buffer + start, vlen);
                free(ctx->retry_after);
                ctx->retry_after = copy;
                ctx->retry_after_len = vlen;
            }
        }
    }

    return total;
}

static int apply_protocol_restrictions(CURL *easy, int is_https) {
    long allowed_protos = ESPECTRAL_CURLPROTO_HTTP | ESPECTRAL_CURLPROTO_HTTPS;
    long redir_protos = is_https
        ? ESPECTRAL_CURLPROTO_HTTPS
        : (ESPECTRAL_CURLPROTO_HTTP | ESPECTRAL_CURLPROTO_HTTPS);
    const char *redir_str = is_https ? "https" : "http,https";

    CURLcode rc1 = g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_PROTOCOLS, allowed_protos);
    if (rc1 != ESPECTRAL_CURLE_OK) {
        rc1 = g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_PROTOCOLS_STR, "http,https");
    }
    if (rc1 != ESPECTRAL_CURLE_OK) {
        return 0;
    }

    CURLcode rc2 = g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_REDIR_PROTOCOLS, redir_protos);
    if (rc2 != ESPECTRAL_CURLE_OK) {
        rc2 = g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_REDIR_PROTOCOLS_STR, redir_str);
    }
    return rc2 == ESPECTRAL_CURLE_OK;
}

int32_t espectral_winhttp_available(void) {
    return ensure_curl_loaded() ? 1 : 0;
}

uint64_t espectral_winhttp_request(
    const uint8_t *method_ptr, size_t method_len,
    const uint8_t *url_ptr, size_t url_len,
    const uint8_t *headers_ptr, size_t headers_len,
    const uint8_t *body_ptr, size_t body_len,
    uint32_t timeout_ms,
    uint64_t max_bytes
) {
    if (!ensure_curl_loaded()) {
        return 0;
    }

    EspectralWinHttpResult *res = (EspectralWinHttpResult *)calloc(1, sizeof(EspectralWinHttpResult));
    if (res == NULL) {
        return 0;
    }

    CURL *easy = NULL;
    char *method_cstr = NULL;
    char *url_cstr = NULL;
    struct curl_slist *hdr_list = NULL;
    CurlTransferCtx ctx;
    memset(&ctx, 0, sizeof(ctx));
    ctx.max_bytes = max_bytes;

    if (method_ptr == NULL || method_len == 0 || method_len > 32u ||
        url_ptr == NULL || url_len == 0) {
        set_error_text(res, 0, "curl invalid input");
        goto cleanup;
    }
    if (body_len > 0 && body_ptr == NULL) {
        set_error_text(res, 0, "curl null request body");
        goto cleanup;
    }
    if (headers_len > 0 && headers_ptr == NULL) {
        set_error_text(res, 0, "curl null request headers");
        goto cleanup;
    }
    if (memchr(method_ptr, '\0', method_len) != NULL ||
        memchr(url_ptr, '\0', url_len) != NULL ||
        (headers_len > 0 && memchr(headers_ptr, '\0', headers_len) != NULL)) {
        set_error_text(res, 0, "curl embedded NUL in request parameter");
        goto cleanup;
    }
    if (body_len > (size_t)INT64_MAX) {
        set_error_text(res, 0, "curl request body too large");
        goto cleanup;
    }

    int is_http = ascii_starts_with_ci(url_ptr, url_len, "http://");
    int is_https = ascii_starts_with_ci(url_ptr, url_len, "https://");
    if (!is_http && !is_https) {
        set_error_text(res, 0, "curl unsupported URL scheme");
        goto cleanup;
    }

    method_cstr = (char *)malloc(method_len + 1u);
    url_cstr = (char *)malloc(url_len + 1u);
    if (method_cstr == NULL || url_cstr == NULL) {
        set_error_text(res, 0, "curl out of memory");
        goto cleanup;
    }
    for (size_t i = 0; i < method_len; ++i) {
        unsigned char c = method_ptr[i];
        if (c <= 0x20u || c >= 0x7Fu) {
            set_error_text(res, 0, "curl invalid HTTP method");
            goto cleanup;
        }
        method_cstr[i] = (char)toupper(c);
    }
    method_cstr[method_len] = '\0';

    memcpy(url_cstr, url_ptr, url_len);
    url_cstr[url_len] = '\0';

    easy = g_curl.easy_init();
    if (easy == NULL) {
        set_error_text(res, 0, "curl easy_init failed");
        goto cleanup;
    }

    // Security & redirect policy (matching WinHTTP Schannel hardening).
    if (g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_URL, url_cstr) != ESPECTRAL_CURLE_OK ||
        g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_NOSIGNAL, 1L) != ESPECTRAL_CURLE_OK ||
        g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_SSL_VERIFYPEER, 1L) != ESPECTRAL_CURLE_OK ||
        g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_SSL_VERIFYHOST, 2L) != ESPECTRAL_CURLE_OK ||
        g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_SSLVERSION, ESPECTRAL_CURL_SSLVERSION_TLSv1_2) != ESPECTRAL_CURLE_OK ||
        g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_FOLLOWLOCATION, 1L) != ESPECTRAL_CURLE_OK ||
        g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_MAXREDIRS, 5L) != ESPECTRAL_CURLE_OK ||
        g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_UNRESTRICTED_AUTH, 0L) != ESPECTRAL_CURLE_OK ||
        !apply_protocol_restrictions(easy, is_https)) {
        set_error_text(res, 0, "curl failed to configure security options");
        goto cleanup;
    }

    // Timeouts: total timeout_ms (default 120s), connect capped at min(timeout, 15s).
    long total_ms = 120000L;
    if (timeout_ms > 0u) {
        total_ms = ((uint64_t)timeout_ms > (uint64_t)LONG_MAX) ? LONG_MAX : (long)timeout_ms;
    }
    long connect_ms = (total_ms < 15000L) ? total_ms : 15000L;
    (void)g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_TIMEOUT_MS, total_ms);
    (void)g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_CONNECTTIMEOUT_MS, connect_ms);

    // Parse CRLF-separated `Name: Value\r\n` request headers.
    int has_user_agent = 0;
    int has_expect = 0;
    int has_content_type = 0;
    int has_range = 0;
    int has_accept_encoding = 0;

    if (headers_len > 0) {
        size_t pos = 0;
        while (pos < headers_len) {
            size_t line_start = pos;
            while (pos < headers_len && headers_ptr[pos] != '\n') {
                ++pos;
            }
            size_t line_end = pos;
            if (pos < headers_len && headers_ptr[pos] == '\n') {
                ++pos;
            }
            while (line_end > line_start && headers_ptr[line_end - 1u] == '\r') {
                --line_end;
            }
            size_t line_len = line_end - line_start;
            if (line_len == 0) {
                continue;
            }
            // Reject stray CR inside header line.
            if (memchr(headers_ptr + line_start, '\r', line_len) != NULL) {
                set_error_text(res, 0, "curl malformed header line");
                goto cleanup;
            }
            const uint8_t *colon = (const uint8_t *)memchr(headers_ptr + line_start, ':', line_len);
            if (colon == NULL || colon == headers_ptr + line_start) {
                set_error_text(res, 0, "curl malformed header without colon");
                goto cleanup;
            }
            size_t name_len = (size_t)(colon - (headers_ptr + line_start));
            const char *name_ptr = (const char *)(headers_ptr + line_start);
            if (ascii_eq_ci(name_ptr, name_len, "user-agent")) {
                has_user_agent = 1;
            } else if (ascii_eq_ci(name_ptr, name_len, "expect")) {
                has_expect = 1;
            } else if (ascii_eq_ci(name_ptr, name_len, "content-type")) {
                has_content_type = 1;
            } else if (ascii_eq_ci(name_ptr, name_len, "range")) {
                has_range = 1;
            } else if (ascii_eq_ci(name_ptr, name_len, "accept-encoding")) {
                has_accept_encoding = 1;
            }

            char *line_cstr = (char *)malloc(line_len + 1u);
            if (line_cstr == NULL) {
                set_error_text(res, 0, "curl out of memory");
                goto cleanup;
            }
            memcpy(line_cstr, headers_ptr + line_start, line_len);
            line_cstr[line_len] = '\0';

            struct curl_slist *next_list = g_curl.slist_append(hdr_list, line_cstr);
            free(line_cstr);
            if (next_list == NULL) {
                set_error_text(res, 0, "curl header list append failed");
                goto cleanup;
            }
            hdr_list = next_list;
        }
    }

    if (!has_user_agent) {
        (void)g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_USERAGENT, ESPECTRAL_DEFAULT_USER_AGENT);
    }

    // Enable transparent decompression unless the caller requested a byte Range
    // or explicitly configured Accept-Encoding.
    if (!has_range && !has_accept_encoding) {
        (void)g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_ACCEPT_ENCODING, "");
    }

    // Configure HTTP method and optional request body.
    int uses_postfields = 0;
    if (strcmp(method_cstr, "GET") == 0) {
        if (body_len == 0) {
            (void)g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_HTTPGET, 1L);
        } else {
            (void)g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_POSTFIELDS, (const void *)body_ptr);
            (void)g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_POSTFIELDSIZE_LARGE, (curl_off_t)body_len);
            (void)g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_CUSTOMREQUEST, "GET");
            uses_postfields = 1;
        }
    } else if (strcmp(method_cstr, "HEAD") == 0) {
        (void)g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_NOBODY, 1L);
    } else if (strcmp(method_cstr, "POST") == 0) {
        const void *pf = (body_len > 0) ? (const void *)body_ptr : (const void *)"";
        (void)g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_POST, 1L);
        (void)g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_POSTFIELDS, pf);
        (void)g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_POSTFIELDSIZE_LARGE, (curl_off_t)body_len);
        uses_postfields = 1;
    } else if (strcmp(method_cstr, "PUT") == 0) {
        const void *pf = (body_len > 0) ? (const void *)body_ptr : (const void *)"";
        (void)g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_POSTFIELDS, pf);
        (void)g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_POSTFIELDSIZE_LARGE, (curl_off_t)body_len);
        (void)g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_CUSTOMREQUEST, "PUT");
        uses_postfields = 1;
    } else {
        // DELETE and any other custom HTTP method.
        if (body_len > 0) {
            (void)g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_POSTFIELDS, (const void *)body_ptr);
            (void)g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_POSTFIELDSIZE_LARGE, (curl_off_t)body_len);
            uses_postfields = 1;
        }
        (void)g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_CUSTOMREQUEST, method_cstr);
    }

    // Avoid libcurl's 1-second Expect: 100-continue stall and unsolicited
    // application/x-www-form-urlencoded default when caller omitted them.
    if (uses_postfields && !has_expect) {
        struct curl_slist *next_list = g_curl.slist_append(hdr_list, "Expect:");
        if (next_list == NULL) {
            set_error_text(res, 0, "curl header list append failed");
            goto cleanup;
        }
        hdr_list = next_list;
    }
    if (uses_postfields && !has_content_type) {
        struct curl_slist *next_list = g_curl.slist_append(hdr_list, "Content-Type:");
        if (next_list == NULL) {
            set_error_text(res, 0, "curl header list append failed");
            goto cleanup;
        }
        hdr_list = next_list;
    }

    if (hdr_list != NULL) {
        if (g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_HTTPHEADER, hdr_list) != ESPECTRAL_CURLE_OK) {
            set_error_text(res, 0, "curl failed to set headers");
            goto cleanup;
        }
    }

    (void)g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_WRITEFUNCTION, curl_write_cb);
    (void)g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_WRITEDATA, (void *)&ctx);
    (void)g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_HEADERFUNCTION, curl_header_cb);
    (void)g_curl.easy_setopt(easy, ESPECTRAL_CURLOPT_HEADERDATA, (void *)&ctx);

    CURLcode perf_rc = g_curl.easy_perform(easy);

    long http_code = 0;
    if (g_curl.easy_getinfo(easy, ESPECTRAL_CURLINFO_RESPONSE_CODE, &http_code) == ESPECTRAL_CURLE_OK) {
        if (http_code >= 0 && http_code <= 65535L) {
            res->status = (uint32_t)http_code;
        }
    }

    res->retry_after = ctx.retry_after;
    res->retry_after_len = ctx.retry_after_len;
    ctx.retry_after = NULL;
    ctx.retry_after_len = 0;

    if (ctx.exceeded_max_bytes) {
        set_error_text(res, (uint32_t)perf_rc, "response exceeded max_bytes");
        goto cleanup;
    }
    if (ctx.oom) {
        set_error_text(res, (uint32_t)perf_rc, "curl alloc response body failed");
        goto cleanup;
    }
    if (perf_rc != ESPECTRAL_CURLE_OK) {
        const char *detail = g_curl.easy_strerror(perf_rc);
        set_error_fmt(res, (uint32_t)perf_rc, "perform", detail);
        goto cleanup;
    }

    res->body = ctx.buf;
    res->body_len = ctx.len;
    ctx.buf = NULL;
    res->ok = 1;

cleanup:
    free(ctx.buf);
    free(ctx.retry_after);
    if (hdr_list != NULL) {
        g_curl.slist_free_all(hdr_list);
    }
    if (easy != NULL) {
        g_curl.easy_cleanup(easy);
    }
    free(url_cstr);
    free(method_cstr);
    return (uint64_t)(uintptr_t)res;
}

int32_t espectral_winhttp_ok(uint64_t h) {
    if (h == 0) {
        return 0;
    }
    return ((const EspectralWinHttpResult *)(uintptr_t)h)->ok;
}

uint32_t espectral_winhttp_status(uint64_t h) {
    if (h == 0) {
        return 0;
    }
    return ((const EspectralWinHttpResult *)(uintptr_t)h)->status;
}

uint32_t espectral_winhttp_win32_err(uint64_t h) {
    if (h == 0) {
        return 0;
    }
    return ((const EspectralWinHttpResult *)(uintptr_t)h)->win32_err;
}

uint64_t espectral_winhttp_body_len(uint64_t h) {
    if (h == 0) {
        return 0;
    }
    return (uint64_t)((const EspectralWinHttpResult *)(uintptr_t)h)->body_len;
}

uint64_t espectral_winhttp_copy_body(uint64_t h, uint8_t *dst_ptr, size_t dst_len) {
    if (h == 0) {
        return 0;
    }
    const EspectralWinHttpResult *r = (const EspectralWinHttpResult *)(uintptr_t)h;
    return copy_bytes(r->body, r->body_len, dst_ptr, dst_len);
}

uint64_t espectral_winhttp_retry_after_len(uint64_t h) {
    if (h == 0) {
        return 0;
    }
    return (uint64_t)((const EspectralWinHttpResult *)(uintptr_t)h)->retry_after_len;
}

uint64_t espectral_winhttp_copy_retry_after(uint64_t h, uint8_t *dst_ptr, size_t dst_len) {
    if (h == 0) {
        return 0;
    }
    const EspectralWinHttpResult *r = (const EspectralWinHttpResult *)(uintptr_t)h;
    return copy_bytes(r->retry_after, r->retry_after_len, dst_ptr, dst_len);
}

uint64_t espectral_winhttp_error_len(uint64_t h) {
    if (h == 0) {
        return 0;
    }
    return (uint64_t)((const EspectralWinHttpResult *)(uintptr_t)h)->error_len;
}

uint64_t espectral_winhttp_copy_error(uint64_t h, uint8_t *dst_ptr, size_t dst_len) {
    if (h == 0) {
        return 0;
    }
    const EspectralWinHttpResult *r = (const EspectralWinHttpResult *)(uintptr_t)h;
    return copy_bytes((const uint8_t *)r->error, r->error_len, dst_ptr, dst_len);
}

void espectral_winhttp_free(uint64_t h) {
    if (h == 0) {
        return;
    }
    EspectralWinHttpResult *r = (EspectralWinHttpResult *)(uintptr_t)h;
    free(r->body);
    free(r->retry_after);
    free(r->error);
    free(r);
}
