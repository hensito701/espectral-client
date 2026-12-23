#ifndef _POSIX_C_SOURCE
#define _POSIX_C_SOURCE 200809L
#endif

#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <poll.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/types.h>
#include <sys/un.h>
#include <time.h>
#include <unistd.h>

typedef struct {
    int fd;
} EspectralDiscordIpc;

static int64_t monotonic_ms(void) {
    struct timespec ts;
    if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0) {
        return 0;
    }
    return (int64_t)ts.tv_sec * 1000 + (int64_t)(ts.tv_nsec / 1000000L);
}

static int try_connect_unix(const char *path) {
    if (path == NULL || path[0] == '\0') {
        return -1;
    }
    size_t plen = strlen(path);
    struct sockaddr_un addr;
    memset(&addr, 0, sizeof(addr));
    if (plen >= sizeof(addr.sun_path)) {
        return -1;
    }
    addr.sun_family = AF_UNIX;
    memcpy(addr.sun_path, path, plen + 1);

    int fd = socket(AF_UNIX, SOCK_STREAM, 0);
    if (fd < 0) {
        return -1;
    }

    (void)fcntl(fd, F_SETFD, FD_CLOEXEC);

    int flags = fcntl(fd, F_GETFL, 0);
    if (flags < 0 || fcntl(fd, F_SETFL, flags | O_NONBLOCK) < 0) {
        close(fd);
        return -1;
    }

#if defined(SO_NOSIGPIPE)
    int one = 1;
    (void)setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &one, sizeof(one));
#endif

    int rc = connect(fd, (const struct sockaddr *)&addr, sizeof(addr));
    if (rc != 0) {
        if (errno != EINPROGRESS) {
            close(fd);
            return -1;
        }
        struct pollfd pfd;
        pfd.fd = fd;
        pfd.events = POLLOUT;
        pfd.revents = 0;
        int prc;
        do {
            prc = poll(&pfd, 1, 250);
        } while (prc < 0 && errno == EINTR);
        if (prc <= 0) {
            close(fd);
            return -1;
        }
        int so_err = 0;
        socklen_t so_len = (socklen_t)sizeof(so_err);
        if (getsockopt(fd, SOL_SOCKET, SO_ERROR, &so_err, &so_len) != 0 || so_err != 0) {
            close(fd);
            return -1;
        }
    }

    return fd;
}

static int try_connect_dir_range(const char *dir, const char *sub) {
    if (dir == NULL || dir[0] == '\0') {
        return -1;
    }
    char path[sizeof(((struct sockaddr_un *)0)->sun_path)];
    for (int i = 0; i < 10; ++i) {
        int n;
        if (sub != NULL && sub[0] != '\0') {
            n = snprintf(path, sizeof(path), "%s/%s/discord-ipc-%d", dir, sub, i);
        } else {
            n = snprintf(path, sizeof(path), "%s/discord-ipc-%d", dir, i);
        }
        if (n <= 0 || (size_t)n >= sizeof(path)) {
            continue;
        }
        int fd = try_connect_unix(path);
        if (fd >= 0) {
            return fd;
        }
    }
    return -1;
}

uint64_t espectral_discord_open(const uint8_t *override_ptr, size_t override_len) {
    int fd = -1;

    if (override_len > 0) {
        if (override_ptr == NULL) {
            return 0;
        }
        if (memchr(override_ptr, '\0', override_len) != NULL) {
            return 0;
        }
        char path[sizeof(((struct sockaddr_un *)0)->sun_path)];
        if (override_len >= sizeof(path)) {
            return 0;
        }
        memcpy(path, override_ptr, override_len);
        path[override_len] = '\0';
        fd = try_connect_unix(path);
    } else {
        const char *xdg = getenv("XDG_RUNTIME_DIR");
        if (xdg != NULL && xdg[0] != '\0') {
            fd = try_connect_dir_range(xdg, NULL);
            if (fd < 0) {
                fd = try_connect_dir_range(xdg, "app/com.discordapp.Discord");
            }
            if (fd < 0) {
                fd = try_connect_dir_range(xdg, "snap.discord");
            }
        }
        if (fd < 0) {
            fd = try_connect_dir_range("/tmp", NULL);
        }
    }

    if (fd < 0) {
        return 0;
    }

    EspectralDiscordIpc *ipc = (EspectralDiscordIpc *)malloc(sizeof(EspectralDiscordIpc));
    if (ipc == NULL) {
        close(fd);
        return 0;
    }
    ipc->fd = fd;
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
    int fd = ipc->fd;
    if (fd < 0) {
        return 0;
    }

    int send_flags = 0;
#ifdef MSG_NOSIGNAL
    send_flags |= MSG_NOSIGNAL;
#endif

    const int64_t deadline_ms = monotonic_ms() + 2000;
    size_t sent = 0;
    while (sent < data_len) {
        ssize_t n = send(fd, data_ptr + sent, data_len - sent, send_flags);
        if (n > 0) {
            sent += (size_t)n;
            continue;
        }
        if (n < 0 && errno == EINTR) {
            continue;
        }
        if (n < 0 && (errno == EAGAIN || errno == EWOULDBLOCK)) {
            int64_t rem = deadline_ms - monotonic_ms();
            if (rem <= 0) {
                return 0;
            }
            struct pollfd pfd;
            pfd.fd = fd;
            pfd.events = POLLOUT;
            pfd.revents = 0;
            int wait_ms = rem > (int64_t)INT_MAX ? INT_MAX : (int)rem;
            int prc = poll(&pfd, 1, wait_ms);
            if (prc < 0 && errno == EINTR) {
                continue;
            }
            if (prc <= 0) {
                return 0;
            }
            continue;
        }
        return 0;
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
    int fd = ipc->fd;
    if (fd < 0) {
        return -1;
    }

    const int64_t deadline_ms = monotonic_ms() + (int64_t)timeout_ms;
    size_t got = 0;
    while (got < dst_len) {
        int64_t rem = deadline_ms - monotonic_ms();
        int wait_ms;
        if (rem <= 0) {
            wait_ms = 0;
        } else {
            wait_ms = rem > (int64_t)INT_MAX ? INT_MAX : (int)rem;
        }

        struct pollfd pfd;
        pfd.fd = fd;
        pfd.events = POLLIN;
        pfd.revents = 0;
        int prc = poll(&pfd, 1, wait_ms);
        if (prc < 0 && errno == EINTR) {
            continue;
        }
        if (prc <= 0) {
            return -1;
        }

        ssize_t n = recv(fd, dst_ptr + got, dst_len - got, 0);
        if (n > 0) {
            got += (size_t)n;
            continue;
        }
        if (n == 0) {
            return -1;
        }
        if (errno == EINTR || errno == EAGAIN || errno == EWOULDBLOCK) {
            if (monotonic_ms() >= deadline_ms) {
                return -1;
            }
            continue;
        }
        return -1;
    }
    return (int64_t)got;
}

void espectral_discord_close(uint64_t h) {
    if (h == 0) {
        return;
    }
    EspectralDiscordIpc *ipc = (EspectralDiscordIpc *)(uintptr_t)h;
    if (ipc->fd >= 0) {
        close(ipc->fd);
        ipc->fd = -1;
    }
    free(ipc);
}
