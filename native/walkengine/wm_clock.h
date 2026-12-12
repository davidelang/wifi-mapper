#ifndef WM_CLOCK_H
#define WM_CLOCK_H

#include <stdint.h>

/* The one monotonic clock. Debug and release read CLOCK_MONOTONIC here.
 * Qa sets the harness clock through wm_set_fake_mono_ms. */
uint64_t wm_mono_ms(void);
void wm_set_fake_mono_ms(uint64_t ms, int enabled);
void wm_sleep_us(unsigned us);

#endif
