#include <limits.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include <windows.h>
#include <winhttp.h>

#ifndef WINHTTP_FLAG_SECURE_PROTOCOL_TLS1_3
#define WINHTTP_FLAG_SECURE_PROTOCOL_TLS1_3 0x00002000
#endif

#ifndef WINHTTP_DECOMPRESSION_FLAG_GZIP
#define WINHTTP_DECOMPRESSION_FLAG_GZIP 0x00000001
#endif

#ifndef WINHTTP_DECOMPRESSION_FLAG_DEFLATE
#define WINHTTP_DECOMPRESSION_FLAG_DEFLATE 0x00000002
#endif

#ifndef WINHTTP_OPTION_DECOMPRESSION
#define WINHTTP_OPTION_DECOMPRESSION 118
#endif

#ifndef WINHTTP_OPTION_REDIRECT_POLICY
#define WINHTTP_OPTION_REDIRECT_POLICY 88
#endif

#ifndef WINHTTP_OPTION_REDIRECT_POLICY_DISALLOW_HTTPS_TO_HTTP
#define WINHTTP_OPTION_REDIRECT_POLICY_DISALLOW_HTTPS_TO_HTTP 0x1
#endif

#ifndef WINHTTP_ACCESS_TYPE_AUTOMATIC_PROXY
#define WINHTTP_ACCESS_TYPE_AUTOMATIC_PROXY 4
#endif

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

static void set_error_msg(EspectralWinHttpResult *res, uint32_t err, const char *stage) {
    char buf[256];
    int n;
    if (err != 0) {
        n = snprintf(buf, sizeof(buf), "winhttp %s failed (err=%u)", stage, (unsigned)err);
    } else {
        n = snprintf(buf, sizeof(buf), "winhttp %s failed", stage);
    }
    if (n <= 0) {
        return;
    }
    size_t len = (size_t)n;
    if (len >= sizeof(buf)) {
        len = sizeof(buf) - 1;
    }
    char *copy = (char *)malloc(len);
    if (copy == NULL) {
        return;
    }
    memcpy(copy, buf, len);
    free(res->error);
    res->error = copy;
    res->error_len = len;
    res->win32_err = err;
}

static wchar_t *utf8_to_wide(const uint8_t *ptr, size_t len, size_t *out_len) {
    *out_len = 0;
    if (len == 0) {
        wchar_t *empty = (wchar_t *)calloc(1, sizeof(wchar_t));
        return empty;
    }
    if (ptr == NULL || len > (size_t)INT_MAX) {
        return NULL;
    }
    int needed = MultiByteToWideChar(
        CP_UTF8,
        MB_ERR_INVALID_CHARS,
        (const char *)ptr,
        (int)len,
        NULL,
        0
    );
    if (needed <= 0) {
        return NULL;
    }
    wchar_t *wbuf = (wchar_t *)malloc(((size_t)needed + 1) * sizeof(wchar_t));
    if (wbuf == NULL) {
        return NULL;
    }
    int wrote = MultiByteToWideChar(
        CP_UTF8,
        MB_ERR_INVALID_CHARS,
        (const char *)ptr,
        (int)len,
        wbuf,
        needed
    );
    if (wrote <= 0) {
        free(wbuf);
        return NULL;
    }
    wbuf[wrote] = L'\0';
    *out_len = (size_t)wrote;
    return wbuf;
}

static uint8_t *wide_to_utf8(const wchar_t *wptr, size_t wlen, size_t *out_len) {
    *out_len = 0;
    if (wptr == NULL || wlen == 0 || wlen > (size_t)INT_MAX) {
        return NULL;
    }
    int needed = WideCharToMultiByte(
        CP_UTF8,
        0,
        wptr,
        (int)wlen,
        NULL,
        0,
        NULL,
        NULL
    );
    if (needed <= 0) {
        return NULL;
    }
    uint8_t *buf = (uint8_t *)malloc((size_t)needed);
    if (buf == NULL) {
        return NULL;
    }
    int wrote = WideCharToMultiByte(
        CP_UTF8,
        0,
        wptr,
        (int)wlen,
        (char *)buf,
        needed,
        NULL,
        NULL
    );
    if (wrote <= 0) {
        free(buf);
        return NULL;
    }
    *out_len = (size_t)wrote;
    return buf;
}

static wchar_t *dup_wide_range(const wchar_t *src, DWORD len) {
    wchar_t *out = (wchar_t *)malloc(((size_t)len + 1) * sizeof(wchar_t));
    if (out == NULL) {
        return NULL;
    }
    if (len > 0) {
        memcpy(out, src, (size_t)len * sizeof(wchar_t));
    }
    out[len] = L'\0';
    return out;
}

static int clamp_timeout_ms(uint32_t ms, int cap) {
    if (ms == 0) {
        return cap;
    }
    if (ms > (uint32_t)INT_MAX) {
        return INT_MAX;
    }
    int v = (int)ms;
    return (cap > 0 && v > cap) ? cap : v;
}

static uint64_t copy_bytes(const uint8_t *src, size_t src_len, uint8_t *dst, size_t dst_len) {
    if (src == NULL || dst == NULL || src_len == 0 || dst_len == 0) {
        return 0;
    }
    size_t n = (src_len < dst_len) ? src_len : dst_len;
    memcpy(dst, src, n);
    return (uint64_t)n;
}

int32_t espectral_winhttp_available(void) {
    return 1;
}

uint64_t espectral_winhttp_request(
    const uint8_t *method_ptr, size_t method_len,
    const uint8_t *url_ptr, size_t url_len,
    const uint8_t *headers_ptr, size_t headers_len,
    const uint8_t *body_ptr, size_t body_len,
    uint32_t timeout_ms,
    uint64_t max_bytes
) {
    EspectralWinHttpResult *res = (EspectralWinHttpResult *)calloc(1, sizeof(EspectralWinHttpResult));
    if (res == NULL) {
        return 0;
    }

    HINTERNET hSession = NULL;
    HINTERNET hConnect = NULL;
    HINTERNET hRequest = NULL;
    wchar_t *wmethod = NULL;
    wchar_t *wurl = NULL;
    wchar_t *whost = NULL;
    wchar_t *wpath = NULL;
    wchar_t *wheaders = NULL;
    uint8_t *resp_buf = NULL;
    size_t resp_len = 0;
    size_t resp_cap = 0;

    if (method_len == 0 || url_len == 0) {
        set_error_msg(res, ERROR_INVALID_PARAMETER, "invalid input");
        goto cleanup;
    }
    if (body_len > (size_t)UINT32_MAX) {
        set_error_msg(res, ERROR_INVALID_PARAMETER, "request body too large");
        goto cleanup;
    }

    size_t wmethod_len = 0;
    wmethod = utf8_to_wide(method_ptr, method_len, &wmethod_len);
    if (wmethod == NULL || wmethod_len == 0) {
        set_error_msg(res, GetLastError(), "method utf8 decode");
        goto cleanup;
    }

    size_t wurl_len = 0;
    wurl = utf8_to_wide(url_ptr, url_len, &wurl_len);
    if (wurl == NULL || wurl_len == 0) {
        set_error_msg(res, GetLastError(), "url utf8 decode");
        goto cleanup;
    }

    URL_COMPONENTS uc;
    memset(&uc, 0, sizeof(uc));
    uc.dwStructSize = sizeof(uc);
    uc.dwSchemeLength = (DWORD)-1;
    uc.dwHostNameLength = (DWORD)-1;
    uc.dwUrlPathLength = (DWORD)-1;
    uc.dwExtraInfoLength = (DWORD)-1;

    if (!WinHttpCrackUrl(wurl, (DWORD)wurl_len, 0, &uc)) {
        set_error_msg(res, GetLastError(), "parse url");
        goto cleanup;
    }
    if (uc.nScheme != INTERNET_SCHEME_HTTP && uc.nScheme != INTERNET_SCHEME_HTTPS) {
        set_error_msg(res, ERROR_WINHTTP_UNRECOGNIZED_SCHEME, "unsupported scheme");
        goto cleanup;
    }
    if (uc.lpszHostName == NULL || uc.dwHostNameLength == 0) {
        set_error_msg(res, ERROR_WINHTTP_INVALID_URL, "empty host");
        goto cleanup;
    }

    whost = dup_wide_range(uc.lpszHostName, uc.dwHostNameLength);
    if (whost == NULL) {
        set_error_msg(res, ERROR_OUTOFMEMORY, "alloc host");
        goto cleanup;
    }

    size_t path_part_len = (uc.lpszUrlPath != NULL) ? (size_t)uc.dwUrlPathLength : 0;
    size_t extra_part_len = (uc.lpszExtraInfo != NULL) ? (size_t)uc.dwExtraInfoLength : 0;
    if (path_part_len == 0) {
        wpath = (wchar_t *)malloc((2 + extra_part_len) * sizeof(wchar_t));
        if (wpath == NULL) {
            set_error_msg(res, ERROR_OUTOFMEMORY, "alloc path");
            goto cleanup;
        }
        wpath[0] = L'/';
        if (extra_part_len > 0) {
            memcpy(wpath + 1, uc.lpszExtraInfo, extra_part_len * sizeof(wchar_t));
        }
        wpath[1 + extra_part_len] = L'\0';
    } else {
        wpath = (wchar_t *)malloc((path_part_len + extra_part_len + 1) * sizeof(wchar_t));
        if (wpath == NULL) {
            set_error_msg(res, ERROR_OUTOFMEMORY, "alloc path");
            goto cleanup;
        }
        memcpy(wpath, uc.lpszUrlPath, path_part_len * sizeof(wchar_t));
        if (extra_part_len > 0) {
            memcpy(wpath + path_part_len, uc.lpszExtraInfo, extra_part_len * sizeof(wchar_t));
        }
        wpath[path_part_len + extra_part_len] = L'\0';
    }

    hSession = WinHttpOpen(
        L"EspectralClient/1.14.2-blood",
        WINHTTP_ACCESS_TYPE_AUTOMATIC_PROXY,
        WINHTTP_NO_PROXY_NAME,
        WINHTTP_NO_PROXY_BYPASS,
        0
    );
    if (hSession == NULL && GetLastError() == ERROR_INVALID_PARAMETER) {
        hSession = WinHttpOpen(
            L"EspectralClient/1.14.2-blood",
            WINHTTP_ACCESS_TYPE_DEFAULT_PROXY,
            WINHTTP_NO_PROXY_NAME,
            WINHTTP_NO_PROXY_BYPASS,
            0
        );
    }
    if (hSession == NULL) {
        set_error_msg(res, GetLastError(), "open session");
        goto cleanup;
    }

    int resolve_ms = clamp_timeout_ms(timeout_ms, 15000);
    int connect_ms = clamp_timeout_ms(timeout_ms, 30000);
    int send_ms = clamp_timeout_ms(timeout_ms, 30000);
    int recv_ms = clamp_timeout_ms(timeout_ms, 120000);
    WinHttpSetTimeouts(hSession, resolve_ms, connect_ms, send_ms, recv_ms);

    DWORD tls_flags = WINHTTP_FLAG_SECURE_PROTOCOL_TLS1_2 | WINHTTP_FLAG_SECURE_PROTOCOL_TLS1_3;
    if (!WinHttpSetOption(hSession, WINHTTP_OPTION_SECURE_PROTOCOLS, &tls_flags, sizeof(tls_flags))) {
        DWORD tls12_only = WINHTTP_FLAG_SECURE_PROTOCOL_TLS1_2;
        (void)WinHttpSetOption(hSession, WINHTTP_OPTION_SECURE_PROTOCOLS, &tls12_only, sizeof(tls12_only));
    }

    DWORD decomp = WINHTTP_DECOMPRESSION_FLAG_GZIP | WINHTTP_DECOMPRESSION_FLAG_DEFLATE;
    (void)WinHttpSetOption(hSession, WINHTTP_OPTION_DECOMPRESSION, &decomp, sizeof(decomp));

    DWORD redirect_policy = WINHTTP_OPTION_REDIRECT_POLICY_DISALLOW_HTTPS_TO_HTTP;
    (void)WinHttpSetOption(hSession, WINHTTP_OPTION_REDIRECT_POLICY, &redirect_policy, sizeof(redirect_policy));

    hConnect = WinHttpConnect(hSession, whost, uc.nPort, 0);
    if (hConnect == NULL) {
        set_error_msg(res, GetLastError(), "connect");
        goto cleanup;
    }

    DWORD req_flags = (uc.nScheme == INTERNET_SCHEME_HTTPS) ? WINHTTP_FLAG_SECURE : 0;
    hRequest = WinHttpOpenRequest(
        hConnect,
        wmethod,
        wpath,
        NULL,
        WINHTTP_NO_REFERER,
        WINHTTP_DEFAULT_ACCEPT_TYPES,
        req_flags
    );
    if (hRequest == NULL) {
        set_error_msg(res, GetLastError(), "open request");
        goto cleanup;
    }

    (void)WinHttpSetOption(hRequest, WINHTTP_OPTION_REDIRECT_POLICY, &redirect_policy, sizeof(redirect_policy));
    (void)WinHttpSetOption(hRequest, WINHTTP_OPTION_DECOMPRESSION, &decomp, sizeof(decomp));

    if (headers_len > 0) {
        size_t wheaders_len = 0;
        wheaders = utf8_to_wide(headers_ptr, headers_len, &wheaders_len);
        if (wheaders == NULL) {
            set_error_msg(res, GetLastError(), "headers utf8 decode");
            goto cleanup;
        }
        if (wheaders_len > 0) {
            if (!WinHttpAddRequestHeaders(
                    hRequest,
                    wheaders,
                    (DWORD)wheaders_len,
                    WINHTTP_ADDREQ_FLAG_ADD | WINHTTP_ADDREQ_FLAG_REPLACE
                )) {
                set_error_msg(res, GetLastError(), "add headers");
                goto cleanup;
            }
        }
    }

    if (!WinHttpSendRequest(
            hRequest,
            WINHTTP_NO_ADDITIONAL_HEADERS,
            0,
            WINHTTP_NO_REQUEST_DATA,
            0,
            (DWORD)body_len,
            0
        )) {
        set_error_msg(res, GetLastError(), "send request");
        goto cleanup;
    }

    if (body_len > 0 && body_ptr != NULL) {
        size_t sent_total = 0;
        while (sent_total < body_len) {
            size_t rem = body_len - sent_total;
            DWORD chunk = (rem > 65536u) ? 65536u : (DWORD)rem;
            DWORD written = 0;
            if (!WinHttpWriteData(hRequest, body_ptr + sent_total, chunk, &written)) {
                set_error_msg(res, GetLastError(), "write body");
                goto cleanup;
            }
            if (written == 0) {
                set_error_msg(res, ERROR_WRITE_FAULT, "write body stalled");
                goto cleanup;
            }
            sent_total += (size_t)written;
        }
    }

    if (!WinHttpReceiveResponse(hRequest, NULL)) {
        set_error_msg(res, GetLastError(), "receive response");
        goto cleanup;
    }

    DWORD status_code = 0;
    DWORD status_size = sizeof(status_code);
    if (!WinHttpQueryHeaders(
            hRequest,
            WINHTTP_QUERY_STATUS_CODE | WINHTTP_QUERY_FLAG_NUMBER,
            WINHTTP_HEADER_NAME_BY_INDEX,
            &status_code,
            &status_size,
            WINHTTP_NO_HEADER_INDEX
        )) {
        set_error_msg(res, GetLastError(), "query status");
        goto cleanup;
    }
    res->status = (uint32_t)status_code;

    DWORD ra_bytes = 0;
    if (!WinHttpQueryHeaders(
            hRequest,
            WINHTTP_QUERY_RETRY_AFTER,
            WINHTTP_HEADER_NAME_BY_INDEX,
            NULL,
            &ra_bytes,
            WINHTTP_NO_HEADER_INDEX
        ) && GetLastError() == ERROR_INSUFFICIENT_BUFFER && ra_bytes > 0) {
        wchar_t *wra = (wchar_t *)malloc(ra_bytes + sizeof(wchar_t));
        if (wra != NULL) {
            DWORD got_bytes = ra_bytes;
            if (WinHttpQueryHeaders(
                    hRequest,
                    WINHTTP_QUERY_RETRY_AFTER,
                    WINHTTP_HEADER_NAME_BY_INDEX,
                    wra,
                    &got_bytes,
                    WINHTTP_NO_HEADER_INDEX
                )) {
                size_t wra_chars = got_bytes / sizeof(wchar_t);
                while (wra_chars > 0 && wra[wra_chars - 1] == L'\0') {
                    wra_chars--;
                }
                res->retry_after = wide_to_utf8(wra, wra_chars, &res->retry_after_len);
            }
            free(wra);
        }
    }

    for (;;) {
        DWORD avail = 0;
        if (!WinHttpQueryDataAvailable(hRequest, &avail)) {
            set_error_msg(res, GetLastError(), "query data available");
            goto cleanup;
        }
        if (avail == 0) {
            break;
        }
        if ((uint64_t)avail > max_bytes || (uint64_t)resp_len > max_bytes - (uint64_t)avail) {
            set_error_msg(res, ERROR_FILE_TOO_LARGE, "response exceeded max_bytes");
            goto cleanup;
        }
        size_t need = resp_len + (size_t)avail;
        if (need > resp_cap) {
            size_t new_cap = (resp_cap == 0) ? 4096u : resp_cap;
            while (new_cap < need) {
                if (new_cap > ((size_t)-1) / 2u) {
                    new_cap = need;
                    break;
                }
                new_cap *= 2u;
            }
            if ((uint64_t)new_cap > max_bytes) {
                new_cap = (size_t)max_bytes;
            }
            uint8_t *grown = (uint8_t *)realloc(resp_buf, new_cap);
            if (grown == NULL) {
                set_error_msg(res, ERROR_OUTOFMEMORY, "alloc response body");
                goto cleanup;
            }
            resp_buf = grown;
            resp_cap = new_cap;
        }
        DWORD read_now = 0;
        if (!WinHttpReadData(hRequest, resp_buf + resp_len, avail, &read_now)) {
            set_error_msg(res, GetLastError(), "read body");
            goto cleanup;
        }
        if (read_now == 0) {
            break;
        }
        resp_len += (size_t)read_now;
    }

    res->body = resp_buf;
    res->body_len = resp_len;
    resp_buf = NULL;
    res->ok = 1;

cleanup:
    free(resp_buf);
    free(wheaders);
    free(wpath);
    free(whost);
    free(wurl);
    free(wmethod);
    if (hRequest != NULL) {
        WinHttpCloseHandle(hRequest);
    }
    if (hConnect != NULL) {
        WinHttpCloseHandle(hConnect);
    }
    if (hSession != NULL) {
        WinHttpCloseHandle(hSession);
    }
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
