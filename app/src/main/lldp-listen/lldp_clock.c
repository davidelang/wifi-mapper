#include "lldp_clock.h"

#include <poll.h>
#include <time.h>

uint64_t lldp_mono_ms(void) {
    struct timespec ts;
    if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0) return 0;
    return (uint64_t)ts.tv_sec * 1000ull + (uint64_t)ts.tv_nsec / 1000000ull;
}

int lldp_poll(struct pollfd *fds, int n, int ms) {
    return poll(fds, (nfds_t)n, ms);
}
