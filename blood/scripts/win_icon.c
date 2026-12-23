// Installs the embedded Espectral icon (Win32 resource ID 1 in espectral.res)
// onto top-level application windows created on the main thread.
//
// `pkg/ui/win/shell_win.c` registers `BloodUiWindowClass` without hIcon/hIconSm
// and never sends WM_SETICON, so Windows otherwise falls back to the generic
// executable icon in the titlebar and taskbar. A lightweight thread-local
// WH_CBT hook catches every top-level window creation (including DComp fallback
// retries) and applies both class and per-window icons.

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
#include <windows.h>
#include <stdlib.h>

static HHOOK g_espectral_cbt_hook = NULL;
static HICON g_espectral_icon_big = NULL;
static HICON g_espectral_icon_small = NULL;

static void espectral_load_icons_once(HINSTANCE hmod) {
    if (!g_espectral_icon_big) {
        g_espectral_icon_big = (HICON)LoadImageW(
            hmod,
            MAKEINTRESOURCEW(1),
            IMAGE_ICON,
            GetSystemMetrics(SM_CXICON),
            GetSystemMetrics(SM_CYICON),
            LR_DEFAULTCOLOR
        );
    }
    if (!g_espectral_icon_small) {
        g_espectral_icon_small = (HICON)LoadImageW(
            hmod,
            MAKEINTRESOURCEW(1),
            IMAGE_ICON,
            GetSystemMetrics(SM_CXSMICON),
            GetSystemMetrics(SM_CYSMICON),
            LR_DEFAULTCOLOR
        );
    }
}

static void espectral_apply_window_icon(HWND hwnd, HINSTANCE hmod) {
    espectral_load_icons_once(hmod);
    if (g_espectral_icon_big) {
        (void)SetClassLongPtrW(hwnd, GCLP_HICON, (LONG_PTR)g_espectral_icon_big);
        (void)SendMessageW(hwnd, WM_SETICON, ICON_BIG, (LPARAM)g_espectral_icon_big);
    }
    if (g_espectral_icon_small) {
        (void)SetClassLongPtrW(hwnd, GCLP_HICONSM, (LONG_PTR)g_espectral_icon_small);
        (void)SendMessageW(hwnd, WM_SETICON, ICON_SMALL, (LPARAM)g_espectral_icon_small);
    }
}

static LRESULT CALLBACK espectral_win_icon_cbt_proc(int code, WPARAM wp, LPARAM lp) {
    if (code == HCBT_CREATEWND && wp != 0) {
        HWND hwnd = (HWND)wp;
        const CBT_CREATEWNDW *cc = (const CBT_CREATEWNDW *)lp;
        HINSTANCE hmod = GetModuleHandleW(NULL);
        BOOL is_toplevel = FALSE;
        if (cc && cc->lpcs) {
            const CREATESTRUCTW *cs = cc->lpcs;
            is_toplevel = (cs->hInstance == hmod) &&
                          ((cs->style & WS_CHILD) == 0) &&
                          ((cs->dwExStyle & WS_EX_TOOLWINDOW) == 0) &&
                          (cs->hwndParent != HWND_MESSAGE);
        } else {
            LONG_PTR style = GetWindowLongPtrW(hwnd, GWL_STYLE);
            LONG_PTR ex_style = GetWindowLongPtrW(hwnd, GWL_EXSTYLE);
            is_toplevel = ((style & WS_CHILD) == 0) &&
                          ((ex_style & WS_EX_TOOLWINDOW) == 0);
        }
        if (is_toplevel) {
            espectral_apply_window_icon(hwnd, hmod);
        }
    }
    return CallNextHookEx(g_espectral_cbt_hook, code, wp, lp);
}

static void espectral_win_icon_shutdown(void) {
    if (g_espectral_cbt_hook) {
        (void)UnhookWindowsHookEx(g_espectral_cbt_hook);
        g_espectral_cbt_hook = NULL;
    }
    if (g_espectral_icon_big) {
        (void)DestroyIcon(g_espectral_icon_big);
        g_espectral_icon_big = NULL;
    }
    if (g_espectral_icon_small) {
        (void)DestroyIcon(g_espectral_icon_small);
        g_espectral_icon_small = NULL;
    }
}

static void espectral_win_icon_install(void) {
    if (g_espectral_cbt_hook) {
        return;
    }
    g_espectral_cbt_hook = SetWindowsHookExW(
        WH_CBT,
        espectral_win_icon_cbt_proc,
        NULL,
        GetCurrentThreadId()
    );
    if (g_espectral_cbt_hook) {
        (void)atexit(espectral_win_icon_shutdown);
    }
}

typedef void (*EspectralCrtInitFn)(void);

#pragma section(".CRT$XCU", read)
__declspec(allocate(".CRT$XCU"))
EspectralCrtInitFn espectral_win_icon_init_ptr = espectral_win_icon_install;
#pragma comment(linker, "/INCLUDE:espectral_win_icon_init_ptr")
