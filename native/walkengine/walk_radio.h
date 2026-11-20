#ifndef WALK_RADIO_H
#define WALK_RADIO_H

#include <stdint.h>

/* Band byte: low 2 bits are 0=2.4, 1=5, 2=6. Bit 2 is set when the frequency escape follows. */
enum { RADIO_ESCAPE_BIT = 4 };

typedef struct RadioEnc {
    int band;
    int channel;
    int width;
    int seg2;
    int escape;
    uint32_t freq_khz;
    uint32_t c0_khz;
    uint32_t c1_khz;
    uint32_t width_khz;
} RadioEnc;

int radio_encode(
    int64_t freq_khz_in, int has_freq_khz,
    int64_t freq_mhz_in, int has_freq_mhz,
    int64_t c0_mhz, int has_c0,
    int64_t c1_mhz, int has_c1,
    int64_t c0_khz_in, int has_c0k,
    int64_t c1_khz_in, int has_c1k,
    int64_t width_khz_in, int has_wk,
    const char *width_label,
    int width_is_int, int width_int,
    RadioEnc *out);

/* -1 when the channel byte is not a primary in that band. Never returns 0 for a bad channel. */
int radio_primary_mhz(int band, int channel);

/* Writes a label. Returns 0 when the code stores no channel_width (unknown). */
int radio_width_text(int code, char *buf, int cap);

/* Derived centres in MHz for a non-escaped width. Returns 0 when a centre is not implied. */
int radio_derived_centres(int band, int channel, int width, int seg2, int *c0_mhz, int *c1_mhz);

#endif
