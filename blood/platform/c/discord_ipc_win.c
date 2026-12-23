#include <limits.h>
#include <stddef.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include <windows.h>

typedef struct {
    HANDLE pipe;
} EspectralDiscordIpc;

static HANDLE try_open_pipe_w(const wchar_t *path) {
    for (int attempt = 0; attempt < 2; ++attempt) {
        HANDLE pipe = CreateFileW(
            path,
            GENERIC_READ | GENERIC_WRITE,
            0,
            NULL,
            OPEN_EXISTING,
            0,
            NULL
        );
        if (pipe != INVALID_HANDLE_VALUE) {
            return pipe;
        }
        if (GetLastError() == ERROR_PIPE_BUSY && attempt == 0) {
            (void)WaitNamedPipeW(path, 200);
            continue;
        }
        break;
    }
    return INVALID_HANDLE_VALUE;
}

static wchar_t *utf8_path_to_wide(const uint8_t *ptr, size_t len) {
    if (ptr == NULL || len == 0 || len > (size_t)INT_MAX) {
        return NULL;
    }
    if (memchr(ptr, '\0', len) != NULL) {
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
    return wbuf;
}

uint64_t espectral_discord_open(const uint8_t *override_ptr, size_t override_len) {
    HANDLE pipe = INVALID_HANDLE_VALUE;

    if (override_len > 0) {
        wchar_t *wpath = utf8_path_to_wide(override_ptr, override_len);
        if (wpath == NULL) {
            return 0;
        }
        pipe = try_open_pipe_w(wpath);
        free(wpath);
    } else {
        wchar_t path[] = L"\\\\.\\pipe\\discord-ipc-0";
        const size_t digit_idx = (sizeof(path) / sizeof(path[0])) - 2;
        for (int i = 0; i < 10; ++i) {
            path[digit_idx] = (wchar_t)(L'0' + i);
            pipe = try_open_pipe_w(path);
            if (pipe != INVALID_HANDLE_VALUE) {
                break;
            }
        }
    }

    if (pipe == INVALID_HANDLE_VALUE) {
        return 0;
    }

    EspectralDiscordIpc *ipc = (EspectralDiscordIpc *)malloc(sizeof(EspectralDiscordIpc));
    if (ipc == NULL) {
        CloseHandle(pipe);
        return 0;
    }
    ipc->pipe = pipe;
    return (uint64_t)(uintptr_t)ipc;
}

int32_t espectral_discord_write(uint64_t h, const uint8_t *data_ptr, size_t data_len) {
    if (h == 0) {
        return 0;
    }
    if (data_len == 0) {
        return 1;
    }
    if (data_ptr == NULL) {
        return 0;
    }
    EspectralDiscordIpc *ipc = (EspectralDiscordIpc *)(uintptr_t)h;
    if (ipc->pipe == INVALID_HANDLE_VALUE) {
        return 0;
    }

    size_t sent = 0;
    while (sent < data_len) {
        size_t rem = data_len - sent;
        DWORD want = (DWORD)(rem > 0x100000u ? 0x100000u : rem);
        DWORD written = 0;
        if (!WriteFile(ipc->pipe, data_ptr + sent, want, &written, NULL) || written == 0) {
            return 0;
        }
        sent += (size_t)written;
    }
    return 1;
}

int64_t espectral_discord_read(uint64_t h, uint8_t *dst_ptr, size_t dst_len, uint32_t timeout_ms) {
    if (h == 0) {
        return -1;
    }
    if (dst_len == 0) {
        return 0;
    }
    if (dst_ptr == NULL) {
        return -1;
    }
    EspectralDiscordIpc *ipc = (EspectralDiscordIpc *)(uintptr_t)h;
    if (ipc->pipe == INVALID_HANDLE_VALUE) {
        return -1;
    }

    const uint64_t start_ms = GetTickCount64();
    size_t got = 0;
    while (got < dst_len) {
        DWORD avail = 0;
        if (!PeekNamedPipe(ipc->pipe, NULL, 0, NULL, &avail, NULL)) {
            return -1;
        }
        if (avail > 0) {
            size_t rem = dst_len - got;
            DWORD want = (DWORD)(rem < (size_t)avail ? rem : (size_t)avail);
            DWORD nread = 0;
            if (!ReadFile(ipc->pipe, dst_ptr + got, want, &nread, NULL) || nread == 0) {
                return -1;
            }
            got += (size_t)nread;
            continue;
        }
        uint64_t elapsed = GetTickCount64() - start_ms;
        if (elapsed >= (uint64_t)timeout_ms) {
            return -1;
        }
        uint64_t left = (uint64_t)timeout_ms - elapsed;
        DWORD sleep_ms = left > 10u ? 10u : (DWORD)left;
        Sleep(sleep_ms);
    }
    return (int64_t)got;
}

void espectral_discord_close(uint64_t h) {
    if (h == 0) {
        return;
    }
    EspectralDiscordIpc *ipc = (EspectralDiscordIpc *)(uintptr_t)h;
    if (ipc->pipe != INVALID_HANDLE_VALUE) {
        CloseHandle(ipc->pipe);
        ipc->pipe = INVALID_HANDLE_VALUE;
    }
    free(ipc);
}
