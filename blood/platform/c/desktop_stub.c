#define _POSIX_C_SOURCE 200809L /* kill() under -std=c11 */

#include <errno.h>
#include <limits.h>
#include <signal.h>
#include <stddef.h>
#include <stdint.h>
#include <sys/types.h>

int32_t espectral_desktop_supported(void) {
    return 0;
}

int32_t espectral_desktop_process_running(uint32_t pid) {
    /* 0 and negative pids address process groups. */
    if (pid == 0 || pid > INT_MAX) {
        return 0;
    }
    return kill((pid_t)pid, 0) == 0 || errno != ESRCH;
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
    (void)title;
    (void)title_len;
    (void)filter_desc;
    (void)desc_len;
    (void)filter_pat;
    (void)pat_len;
    (void)out;
    (void)out_cap;
    return 0;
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
    (void)title;
    (void)title_len;
    (void)default_name;
    (void)def_len;
    (void)filter_desc;
    (void)desc_len;
    (void)filter_pat;
    (void)pat_len;
    (void)out;
    (void)out_cap;
    return 0;
}

int32_t espectral_desktop_acquire_single_instance(
    const uint8_t *mutex_name,
    size_t mutex_len,
    const uint8_t *win_title,
    size_t title_len
) {
    (void)mutex_name;
    (void)mutex_len;
    (void)win_title;
    (void)title_len;
    return 1;
}

int32_t espectral_desktop_install_window_hooks(
    const uint8_t *win_title,
    size_t title_len
) {
    (void)win_title;
    (void)title_len;
    return 1;
}

int64_t espectral_desktop_poll_dropped_file(uint8_t *out, size_t out_cap) {
    (void)out;
    (void)out_cap;
    return 0;
}

uint64_t espectral_desktop_total_memory_bytes(void) {
    return 0uLL;
}
