#include "wm_clock.h"

#include <time.h>
#include <unistd.h>

static volatile uint64_t fake_mono_ms;
static volatile int fake_on;

uint64_t wm_mono_ms(void) {
    struct timespec ts;
    if (fake_on) return fake_mono_ms;
    if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0) return 0;
    return (uint64_t)ts.tv_sec * 1000ull + (uint64_t)ts.tv_nsec / 1000000ull;
}

void wm_set_fake_mono_ms(uint64_t ms, int enabled) {
    fake_mono_ms = ms;
    fake_on = enabled ? 1 : 0;
}

void wm_sleep_us(unsigned us) {
    if (us == 0) return;
    usleep(us);
}
