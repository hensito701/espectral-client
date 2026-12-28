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

#include <limits.h>
#include <stddef.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include <windows.h>
#include <commdlg.h>
#include <shellapi.h>

#define ESPECTRAL_FILE_BUF_CHARS 32768u
#define ESPECTRAL_DROP_QUEUE_CAP 32u
#define ESPECTRAL_DROP_MAX_PATH_BYTES 4096u

// Synthesized off-screen mouse position sent to the original WndProc on
// WM_MOUSELEAVE so pkg/ui clears any hovered widget highlight immediately.
#define ESPECTRAL_LEAVE_LPARAM \
    ((LPARAM)(((uint32_t)(uint16_t)(-10000)) | ((uint32_t)(uint16_t)(-10000) << 16)))

typedef struct {
    uint8_t data[ESPECTRAL_DROP_MAX_PATH_BYTES];
    size_t len;
} EspectralDroppedPath;

static SRWLOCK g_drop_lock = SRWLOCK_INIT;
static EspectralDroppedPath g_drop_queue[ESPECTRAL_DROP_QUEUE_CAP];
static size_t g_drop_head = 0;
static size_t g_drop_tail = 0;
static size_t g_drop_count = 0;

static HANDLE g_single_instance_mutex = NULL;
static int g_single_instance_atexit_registered = 0;

static HWND g_hooked_hwnd = NULL;
static WNDPROC g_orig_wndproc = NULL;
static int g_tracking_leave = 0;

static wchar_t *utf8_to_wide(const uint8_t *ptr, size_t len, size_t *out_len) {
    if (out_len != NULL) {
        *out_len = 0;
    }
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
    if (out_len != NULL) {
        *out_len = (size_t)wrote;
    }
    return wbuf;
}

static int64_t wide_to_utf8_into(const wchar_t *wptr, size_t wlen, uint8_t *out, size_t out_cap) {
    if (out == NULL || out_cap == 0 || out_cap > (size_t)INT_MAX) {
        return -1;
    }
    if (wptr == NULL || wlen == 0) {
        return 0;
    }
    if (wlen > (size_t)INT_MAX) {
        return -1;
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
    if (needed <= 0 || (size_t)needed > out_cap) {
        return -1;
    }
    int wrote = WideCharToMultiByte(
        CP_UTF8,
        0,
        wptr,
        (int)wlen,
        (char *)out,
        needed,
        NULL,
        NULL
    );
    if (wrote <= 0) {
        return -1;
    }
    return (int64_t)wrote;
}

// Builds a double-NUL-terminated Win32 lpstrFilter string:
// "<desc>\0<pat>\0All Files (*.*)\0*.*\0\0" (or just All Files when empty).
static wchar_t *build_filter_string(
    const uint8_t *filter_desc,
    size_t desc_len,
    const uint8_t *filter_pat,
    size_t pat_len
) {
    static const wchar_t k_all_desc[] = L"All Files (*.*)";
    static const wchar_t k_all_pat[] = L"*.*";
    const size_t all_desc_len = (sizeof(k_all_desc) / sizeof(wchar_t)) - 1;
    const size_t all_pat_len = (sizeof(k_all_pat) / sizeof(wchar_t)) - 1;

    wchar_t *wdesc = NULL;
    wchar_t *wpat = NULL;
    size_t wdesc_len = 0;
    size_t wpat_len = 0;

    if (desc_len > 0 && pat_len > 0) {
        wdesc = utf8_to_wide(filter_desc, desc_len, &wdesc_len);
        wpat = utf8_to_wide(filter_pat, pat_len, &wpat_len);
        if (wdesc == NULL || wpat == NULL || wdesc_len == 0 || wpat_len == 0) {
            free(wdesc);
            free(wpat);
            wdesc = NULL;
            wpat = NULL;
            wdesc_len = 0;
            wpat_len = 0;
        }
    }

    size_t total = 0;
    if (wdesc_len > 0 && wpat_len > 0) {
        total += wdesc_len + 1 + wpat_len + 1;
    }
    total += all_desc_len + 1 + all_pat_len + 1 + 1;

    wchar_t *buf = (wchar_t *)calloc(total, sizeof(wchar_t));
    if (buf == NULL) {
        free(wdesc);
        free(wpat);
        return NULL;
    }

    size_t pos = 0;
    if (wdesc_len > 0 && wpat_len > 0) {
        memcpy(buf + pos, wdesc, wdesc_len * sizeof(wchar_t));
        pos += wdesc_len + 1;
        memcpy(buf + pos, wpat, wpat_len * sizeof(wchar_t));
        pos += wpat_len + 1;
    }
    memcpy(buf + pos, k_all_desc, all_desc_len * sizeof(wchar_t));
    pos += all_desc_len + 1;
    memcpy(buf + pos, k_all_pat, all_pat_len * sizeof(wchar_t));
    // Trailing double-NUL is already zeroed by calloc.

    free(wdesc);
    free(wpat);
    return buf;
}

static void drop_queue_push(const uint8_t *bytes, size_t len) {
    if (bytes == NULL || len == 0 || len > ESPECTRAL_DROP_MAX_PATH_BYTES) {
        return;
    }
    AcquireSRWLockExclusive(&g_drop_lock);
    if (g_drop_count == ESPECTRAL_DROP_QUEUE_CAP) {
        g_drop_head = (g_drop_head + 1u) % ESPECTRAL_DROP_QUEUE_CAP;
        g_drop_count--;
    }
    EspectralDroppedPath *slot = &g_drop_queue[g_drop_tail];
    memcpy(slot->data, bytes, len);
    slot->len = len;
    g_drop_tail = (g_drop_tail + 1u) % ESPECTRAL_DROP_QUEUE_CAP;
    g_drop_count++;
    ReleaseSRWLockExclusive(&g_drop_lock);
}

static void release_single_instance_mutex(void) {
    if (g_single_instance_mutex != NULL) {
        (void)CloseHandle(g_single_instance_mutex);
        g_single_instance_mutex = NULL;
    }
}

typedef struct {
    HWND visible_hwnd;
    HWND fallback_hwnd;
} EnumWindowCtx;

static BOOL CALLBACK find_thread_window_proc(HWND hwnd, LPARAM lp) {
    EnumWindowCtx *ctx = (EnumWindowCtx *)(uintptr_t)lp;
    LONG_PTR style = GetWindowLongPtrW(hwnd, GWL_STYLE);
    LONG_PTR ex_style = GetWindowLongPtrW(hwnd, GWL_EXSTYLE);
    if ((style & WS_CHILD) != 0 || (ex_style & WS_EX_TOOLWINDOW) != 0) {
        return TRUE;
    }
    if (GetWindow(hwnd, GW_OWNER) != NULL) {
        return TRUE;
    }
    if (IsWindowVisible(hwnd)) {
        ctx->visible_hwnd = hwnd;
        return FALSE;
    }
    if (ctx->fallback_hwnd == NULL) {
        ctx->fallback_hwnd = hwnd;
    }
    return TRUE;
}

static HWND find_app_window(const wchar_t *wide_title, size_t wtitle_len) {
    if (wide_title != NULL && wtitle_len > 0) {
        HWND hwnd = FindWindowW(NULL, wide_title);
        if (hwnd != NULL) {
            DWORD pid = 0;
            (void)GetWindowThreadProcessId(hwnd, &pid);
            if (pid == GetCurrentProcessId()) {
                return hwnd;
            }
        }
    }
    EnumWindowCtx ctx;
    ctx.visible_hwnd = NULL;
    ctx.fallback_hwnd = NULL;
    (void)EnumThreadWindows(GetCurrentThreadId(), find_thread_window_proc, (LPARAM)(uintptr_t)&ctx);
    return (ctx.visible_hwnd != NULL) ? ctx.visible_hwnd : ctx.fallback_hwnd;
}

static LRESULT CALLBACK espectral_desktop_wndproc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp) {
    WNDPROC orig = g_orig_wndproc;
    if (orig == NULL) {
        return DefWindowProcW(hwnd, msg, wp, lp);
    }

    switch (msg) {
        case WM_DROPFILES: {
            HDROP hDrop = (HDROP)wp;
            UINT count = DragQueryFileW(hDrop, 0xFFFFFFFFu, NULL, 0);
            for (UINT i = 0; i < count; i++) {
                UINT needed = DragQueryFileW(hDrop, i, NULL, 0);
                if (needed == 0 || needed > (UINT)INT_MAX - 1u) {
                    continue;
                }
                wchar_t *wpath = (wchar_t *)malloc(((size_t)needed + 1u) * sizeof(wchar_t));
                if (wpath == NULL) {
                    continue;
                }
                UINT copied = DragQueryFileW(hDrop, i, wpath, needed + 1u);
                if (copied > 0) {
                    int utf8_len = WideCharToMultiByte(
                        CP_UTF8,
                        0,
                        wpath,
                        (int)copied,
                        NULL,
                        0,
                        NULL,
                        NULL
                    );
                    if (utf8_len > 0 && (size_t)utf8_len <= ESPECTRAL_DROP_MAX_PATH_BYTES) {
                        uint8_t utf8_buf[ESPECTRAL_DROP_MAX_PATH_BYTES];
                        int wrote = WideCharToMultiByte(
                            CP_UTF8,
                            0,
                            wpath,
                            (int)copied,
                            (char *)utf8_buf,
                            utf8_len,
                            NULL,
                            NULL
                        );
                        if (wrote > 0) {
                            drop_queue_push(utf8_buf, (size_t)wrote);
                        }
                    }
                }
                free(wpath);
            }
            DragFinish(hDrop);
            return 0;
        }
        case WM_MOUSEMOVE: {
            if (!g_tracking_leave) {
                TRACKMOUSEEVENT tme;
                tme.cbSize = sizeof(tme);
                tme.dwFlags = TME_LEAVE;
                tme.hwndTrack = hwnd;
                tme.dwHoverTime = 0;
                if (TrackMouseEvent(&tme)) {
                    g_tracking_leave = 1;
                }
            }
            return CallWindowProcW(orig, hwnd, msg, wp, lp);
        }
        case WM_MOUSELEAVE: {
            g_tracking_leave = 0;
            (void)CallWindowProcW(orig, hwnd, WM_MOUSEMOVE, 0, ESPECTRAL_LEAVE_LPARAM);
            return CallWindowProcW(orig, hwnd, msg, wp, lp);
        }
        case WM_NCDESTROY: {
            (void)SetWindowLongPtrW(hwnd, GWLP_WNDPROC, (LONG_PTR)(uintptr_t)orig);
            g_orig_wndproc = NULL;
            g_hooked_hwnd = NULL;
            g_tracking_leave = 0;
            return CallWindowProcW(orig, hwnd, msg, wp, lp);
        }
        default:
            return CallWindowProcW(orig, hwnd, msg, wp, lp);
    }
}

int32_t espectral_desktop_supported(void) {
    return 1;
}

int64_t espectral_desktop_pick_file(
    const uint8_t *title,
    size_t title_len,
    const uint8_t *filter_desc,
    size_t desc_len,
    const uint8_t *filter_pat,
    size_t pat_len,
    uint8_t *out,
    size_t out_cap
) {
    if (out == NULL || out_cap == 0) {
        return -1;
    }

    wchar_t *wtitle = NULL;
    size_t wtitle_len = 0;
    if (title_len > 0) {
        wtitle = utf8_to_wide(title, title_len, &wtitle_len);
        if (wtitle == NULL) {
            return -1;
        }
    }

    wchar_t *wfilter = build_filter_string(filter_desc, desc_len, filter_pat, pat_len);
    wchar_t *file_buf = (wchar_t *)calloc(ESPECTRAL_FILE_BUF_CHARS, sizeof(wchar_t));
    if (wfilter == NULL || file_buf == NULL) {
        free(wtitle);
        free(wfilter);
        free(file_buf);
        return -1;
    }

    OPENFILENAMEW ofn;
    memset(&ofn, 0, sizeof(ofn));
    ofn.lStructSize = sizeof(ofn);
    ofn.hwndOwner = GetActiveWindow();
    ofn.lpstrFilter = wfilter;
    ofn.nFilterIndex = 1;
    ofn.lpstrFile = file_buf;
    ofn.nMaxFile = (DWORD)ESPECTRAL_FILE_BUF_CHARS;
    ofn.lpstrTitle = (wtitle_len > 0) ? wtitle : NULL;
    ofn.Flags = OFN_FILEMUSTEXIST | OFN_PATHMUSTEXIST | OFN_NOCHANGEDIR | OFN_EXPLORER;

    int64_t result = 0;
    if (GetOpenFileNameW(&ofn)) {
        size_t wlen = wcsnlen(file_buf, ESPECTRAL_FILE_BUF_CHARS);
        result = wide_to_utf8_into(file_buf, wlen, out, out_cap);
    } else {
        DWORD err = CommDlgExtendedError();
        result = (err == 0) ? 0 : -1;
    }

    free(wtitle);
    free(wfilter);
    free(file_buf);
    return result;
}

int64_t espectral_desktop_save_file(
    const uint8_t *title,
    size_t title_len,
    const uint8_t *default_name,
    size_t def_len,
    const uint8_t *filter_desc,
    size_t desc_len,
    const uint8_t *filter_pat,
    size_t pat_len,
    uint8_t *out,
    size_t out_cap
) {
    if (out == NULL || out_cap == 0) {
        return -1;
    }

    wchar_t *wtitle = NULL;
    size_t wtitle_len = 0;
    if (title_len > 0) {
        wtitle = utf8_to_wide(title, title_len, &wtitle_len);
        if (wtitle == NULL) {
            return -1;
        }
    }

    wchar_t *wfilter = build_filter_string(filter_desc, desc_len, filter_pat, pat_len);
    wchar_t *file_buf = (wchar_t *)calloc(ESPECTRAL_FILE_BUF_CHARS, sizeof(wchar_t));
    if (wfilter == NULL || file_buf == NULL) {
        free(wtitle);
        free(wfilter);
        free(file_buf);
        return -1;
    }

    if (def_len > 0) {
        size_t wdef_len = 0;
        wchar_t *wdef = utf8_to_wide(default_name, def_len, &wdef_len);
        if (wdef != NULL && wdef_len > 0) {
            size_t copy_chars = (wdef_len < ESPECTRAL_FILE_BUF_CHARS - 1u)
                ? wdef_len
                : (ESPECTRAL_FILE_BUF_CHARS - 1u);
            memcpy(file_buf, wdef, copy_chars * sizeof(wchar_t));
            file_buf[copy_chars] = L'\0';
        }
        free(wdef);
    }

    OPENFILENAMEW ofn;
    memset(&ofn, 0, sizeof(ofn));
    ofn.lStructSize = sizeof(ofn);
    ofn.hwndOwner = GetActiveWindow();
    ofn.lpstrFilter = wfilter;
    ofn.nFilterIndex = 1;
    ofn.lpstrFile = file_buf;
    ofn.nMaxFile = (DWORD)ESPECTRAL_FILE_BUF_CHARS;
    ofn.lpstrTitle = (wtitle_len > 0) ? wtitle : NULL;
    ofn.Flags = OFN_OVERWRITEPROMPT | OFN_PATHMUSTEXIST | OFN_NOCHANGEDIR | OFN_EXPLORER;

    int64_t result = 0;
    if (GetSaveFileNameW(&ofn)) {
        size_t wlen = wcsnlen(file_buf, ESPECTRAL_FILE_BUF_CHARS);
        result = wide_to_utf8_into(file_buf, wlen, out, out_cap);
    } else {
        DWORD err = CommDlgExtendedError();
        result = (err == 0) ? 0 : -1;
    }

    free(wtitle);
    free(wfilter);
    free(file_buf);
    return result;
}

int32_t espectral_desktop_acquire_single_instance(
    const uint8_t *mutex_name,
    size_t mutex_len,
    const uint8_t *win_title,
    size_t title_len
) {
    if (mutex_name == NULL || mutex_len == 0) {
        return 1;
    }

    size_t wmutex_len = 0;
    wchar_t *wmutex = utf8_to_wide(mutex_name, mutex_len, &wmutex_len);
    if (wmutex == NULL || wmutex_len == 0) {
        free(wmutex);
        return 1;
    }

    SetLastError(0);
    HANDLE h = CreateMutexW(NULL, FALSE, wmutex);
    DWORD err = GetLastError();
    free(wmutex);

    if (h == NULL) {
        return 1;
    }

    if (err == ERROR_ALREADY_EXISTS) {
        (void)CloseHandle(h);
        if (win_title != NULL && title_len > 0) {
            size_t wtitle_len = 0;
            wchar_t *wtitle = utf8_to_wide(win_title, title_len, &wtitle_len);
            if (wtitle != NULL && wtitle_len > 0) {
                HWND hwnd = FindWindowW(NULL, wtitle);
                if (hwnd != NULL) {
                    (void)ShowWindow(hwnd, IsIconic(hwnd) ? SW_RESTORE : SW_SHOW);
                    (void)SetForegroundWindow(hwnd);
                }
            }
            free(wtitle);
        }
        return 0;
    }

    if (g_single_instance_mutex == NULL) {
        g_single_instance_mutex = h;
        if (!g_single_instance_atexit_registered) {
            (void)atexit(release_single_instance_mutex);
            g_single_instance_atexit_registered = 1;
        }
    } else {
        (void)CloseHandle(h);
    }
    return 1;
}

int32_t espectral_desktop_process_running(uint32_t pid) {
    HANDLE h = OpenProcess(SYNCHRONIZE, FALSE, pid);
    if (h == NULL) {
        /* No such pid reports ERROR_INVALID_PARAMETER; access denied means it exists. */
        return GetLastError() != ERROR_INVALID_PARAMETER;
    }
    /* An exited process stays openable while anyone still holds a handle to it. */
    DWORD wait = WaitForSingleObject(h, 0);
    (void)CloseHandle(h);
    return wait != WAIT_OBJECT_0;
}

int32_t espectral_desktop_install_window_hooks(
    const uint8_t *win_title,
    size_t title_len
) {
    wchar_t *wtitle = NULL;
    size_t wtitle_len = 0;
    if (win_title != NULL && title_len > 0) {
        wtitle = utf8_to_wide(win_title, title_len, &wtitle_len);
    }

    HWND hwnd = find_app_window(wtitle, wtitle_len);
    free(wtitle);
    if (hwnd == NULL) {
        return 0;
    }

    if (g_hooked_hwnd == hwnd && g_orig_wndproc != NULL) {
        return 1;
    }

    if (g_hooked_hwnd != NULL && g_orig_wndproc != NULL && IsWindow(g_hooked_hwnd)) {
        (void)SetWindowLongPtrW(g_hooked_hwnd, GWLP_WNDPROC, (LONG_PTR)(uintptr_t)g_orig_wndproc);
        g_hooked_hwnd = NULL;
        g_orig_wndproc = NULL;
        g_tracking_leave = 0;
    }

    DragAcceptFiles(hwnd, TRUE);

    SetLastError(0);
    LONG_PTR prev = SetWindowLongPtrW(hwnd, GWLP_WNDPROC, (LONG_PTR)(uintptr_t)espectral_desktop_wndproc);
    if (prev == 0 && GetLastError() != 0) {
        return 0;
    }

    g_orig_wndproc = (WNDPROC)(uintptr_t)prev;
    g_hooked_hwnd = hwnd;
    g_tracking_leave = 0;
    return 1;
}

int64_t espectral_desktop_poll_dropped_file(uint8_t *out, size_t out_cap) {
    if (out == NULL || out_cap == 0) {
        return 0;
    }

    int64_t result = 0;
    AcquireSRWLockExclusive(&g_drop_lock);
    if (g_drop_count > 0) {
        const EspectralDroppedPath *slot = &g_drop_queue[g_drop_head];
        if (slot->len > out_cap) {
            result = -1;
        } else {
            memcpy(out, slot->data, slot->len);
            result = (int64_t)slot->len;
            g_drop_head = (g_drop_head + 1u) % ESPECTRAL_DROP_QUEUE_CAP;
            g_drop_count--;
        }
    }
    ReleaseSRWLockExclusive(&g_drop_lock);
    return result;
}

uint64_t espectral_desktop_total_memory_bytes(void) {
    MEMORYSTATUSEX ms;
    memset(&ms, 0, sizeof(ms));
    ms.dwLength = sizeof(ms);
    if (!GlobalMemoryStatusEx(&ms)) {
        return 0uLL;
    }
    return (uint64_t)ms.ullTotalPhys;
}
