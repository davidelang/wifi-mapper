#include "walk_engine.h"

#include <math.h>
#include <stdlib.h>
#include <string.h>

static int crc24q(const uint8_t *data, int len) {
    int crc = 0;
    int i, b;
    for (i = 0; i < len; i++) {
        crc ^= ((int)data[i]) << 16;
        for (b = 0; b < 8; b++) {
            crc <<= 1;
            if (crc & 0x1000000) crc ^= 0x1864CFB;
        }
    }
    return crc & 0xFFFFFF;
}

typedef struct Bits {
    const uint8_t *p;
    int nbits;
    int at;
    int ok;
} Bits;

static uint64_t bits_u(Bits *b, int n) {
    uint64_t v = 0;
    int i;
    if (n <= 0 || b->at + n > b->nbits) {
        b->ok = 0;
        return 0;
    }
    for (i = 0; i < n; i++) {
        int bit = 7 - (b->at % 8);
        v = (v << 1) | (uint64_t)((b->p[b->at / 8] >> bit) & 1);
        b->at++;
    }
    return v;
}

static int64_t bits_s(Bits *b, int n) {
    uint64_t v = bits_u(b, n);
    uint64_t sign = 1ULL << (n - 1);
    if (v & sign) return (int64_t)v - (int64_t)(1ULL << n);
    return (int64_t)v;
}

static void mask_ids(uint64_t mask, int width, int *ids, int *n) {
    int i;
    *n = 0;
    for (i = 0; i < width; i++) {
        if ((mask >> (width - 1 - i)) & 1ULL) ids[(*n)++] = i + 1;
    }
}

/* Station ECEF and GPS MSM pseudoranges. 0 when a station and at least one range are present. */
static int parse_base(const uint8_t *bytes, int len, double *bx, double *by, double *bz, double ranges[33], int *have) {
    int i = 0;
    int saw = 0;
    int count = 0;
    memset(ranges, 0, 33 * sizeof(double));
    *have = 0;
    if (bytes == NULL || len < 6) return -1;
    while (i + 6 <= len) {
        int pay;
        int total;
        int crc;
        int got;
        Bits bits;
        int number;
        if (bytes[i] != 0xD3) {
            i++;
            continue;
        }
        pay = ((bytes[i + 1] & 0x03) << 8) | bytes[i + 2];
        total = pay + 6;
        if (pay < 2 || i + total > len) {
            i++;
            continue;
        }
        crc = crc24q(bytes + i, pay + 3);
        got = (bytes[i + pay + 3] << 16) | (bytes[i + pay + 4] << 8) | bytes[i + pay + 5];
        if (crc != got) {
            i++;
            continue;
        }
        bits.p = bytes + i + 3;
        bits.nbits = pay * 8;
        bits.at = 0;
        bits.ok = 1;
        number = (int)bits_u(&bits, 12);
        if (number == 1005 || number == 1006) {
            double x, y, z;
            bits_u(&bits, 12);
            bits_u(&bits, 6);
            bits_u(&bits, 4);
            x = (double)bits_s(&bits, 38) * 0.0001;
            bits_u(&bits, 1);
            bits_u(&bits, 1);
            y = (double)bits_s(&bits, 38) * 0.0001;
            bits_u(&bits, 2);
            z = (double)bits_s(&bits, 38) * 0.0001;
            if (number == 1006) bits_u(&bits, 16);
            if (bits.ok && isfinite(x) && isfinite(y) && isfinite(z)) {
                *bx = x;
                *by = y;
                *bz = z;
                saw = 1;
            }
        } else if (number == 1074 || number == 1077) {
            int extended = number == 1077;
            int fine_bits = extended ? 20 : 15;
            int fine_scale = extended ? 29 : 24;
            int64_t invalid;
            uint64_t sat_mask, sig_mask;
            int sats[64], sigs[32];
            int ns, ng, cell_n, c, s;
            int cells_sat[64 * 32];
            long rough_ms[64];
            long rough_mod[64];
            double light_ms = 299792458.0 * 0.001;
            double scale = pow(2.0, -(double)fine_scale) * light_ms;
            bits_u(&bits, 12);
            bits_u(&bits, 30);
            bits_u(&bits, 1);
            bits_u(&bits, 3);
            bits_u(&bits, 7);
            bits_u(&bits, 2);
            bits_u(&bits, 2);
            bits_u(&bits, 1);
            bits_u(&bits, 3);
            sat_mask = bits_u(&bits, 64);
            sig_mask = bits_u(&bits, 32);
            mask_ids(sat_mask, 64, sats, &ns);
            mask_ids(sig_mask, 32, sigs, &ng);
            cell_n = 0;
            if (bits.ok && ns > 0 && ng > 0) {
                for (s = 0; s < ns; s++) {
                    for (c = 0; c < ng; c++) {
                        if (bits_u(&bits, 1) == 1) cells_sat[cell_n++] = sats[s];
                    }
                }
            }
            if (bits.ok && cell_n > 0 && cell_n <= 64 * 32) {
                int64_t *fine = (int64_t *)calloc((size_t)cell_n, sizeof(int64_t));
                if (fine == NULL) return -1;
                for (s = 0; s < ns; s++) rough_ms[s] = (long)bits_u(&bits, 8);
                if (extended) {
                    for (s = 0; s < ns; s++) bits_u(&bits, 4);
                }
                for (s = 0; s < ns; s++) rough_mod[s] = (long)bits_u(&bits, 10);
                if (extended) {
                    for (s = 0; s < ns; s++) bits_u(&bits, 14);
                }
                invalid = -(1LL << (fine_bits - 1));
                for (c = 0; c < cell_n; c++) fine[c] = bits_s(&bits, fine_bits);
                if (bits.ok) {
                    for (c = 0; c < cell_n; c++) {
                        int sat = cells_sat[c];
                        int sat_index = -1;
                        double range;
                        for (s = 0; s < ns; s++) {
                            if (sats[s] == sat) sat_index = s;
                        }
                        if (sat_index < 0 || sat < 1 || sat > 32) continue;
                        if (rough_ms[sat_index] == 255 || fine[c] == invalid) continue;
                        range = (rough_ms[sat_index] + rough_mod[sat_index] * pow(2.0, -10.0)) * light_ms + fine[c] * scale;
                        if (!isfinite(range)) continue;
                        if (ranges[sat] == 0.0) {
                            ranges[sat] = range;
                            count++;
                        }
                    }
                }
                free(fine);
            }
        }
        i += total;
    }
    *have = count;
    return saw && count > 0 ? 0 : -1;
}

int walk_rtcm_has_base(const uint8_t *bytes, int len) {
    double bx, by, bz;
    double ranges[33];
    int have = 0;
    return parse_base(bytes, len, &bx, &by, &bz, ranges, &have) == 0 ? 1 : 0;
}

int walk_solve_diff_bytes(
    const uint8_t *rtcm, int rtcm_len,
    const double *sats, int n,
    int has_seed, double seed_lat, double seed_lon, int has_h, double seed_h,
    double age_ms,
    double out[5]) {
    double bx, by, bz;
    double ranges[33];
    int have = 0;
    double *rows;
    int used = 0;
    int i;
    int rc;
    if (sats == NULL || n < 4) return -1;
    if (parse_base(rtcm, rtcm_len, &bx, &by, &bz, ranges, &have) != 0) return -1;
    rows = (double *)calloc((size_t)n * 3, sizeof(double));
    if (rows == NULL) return -1;
    for (i = 0; i < n; i++) {
        int svid = (int)sats[i * 4];
        double pr = sats[i * 4 + 1];
        double az = sats[i * 4 + 2];
        double el = sats[i * 4 + 3];
        double range;
        if (svid < 1 || svid > 32) continue;
        range = ranges[svid];
        if (range == 0.0) continue;
        if (!isfinite(pr) || !isfinite(az) || !isfinite(el) || !isfinite(range)) continue;
        rows[used * 3] = pr - range;
        rows[used * 3 + 1] = az;
        rows[used * 3 + 2] = el;
        used++;
    }
    if (used < 4) {
        free(rows);
        return -1;
    }
    rc = walk_solve_diff(bx, by, bz, rows, used, has_seed, seed_lat, seed_lon, has_h, seed_h, age_ms, out);
    free(rows);
    return rc;
}
