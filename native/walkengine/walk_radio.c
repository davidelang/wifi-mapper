#include "walk_radio.h"

#include <stdio.h>
#include <string.h>

static int primary_5(int ch) {
    static const int chs[] = {
        36, 40, 44, 48, 52, 56, 60, 64, 100, 104, 108, 112, 116, 120, 124, 128,
        132, 136, 140, 144, 149, 153, 157, 161, 165, 169, 173, 177
    };
    int i;
    for (i = 0; i < (int)(sizeof(chs) / sizeof(chs[0])); i++) {
        if (chs[i] == ch) return 1;
    }
    return 0;
}

static int mhz_channel_number(int band, int ch) {
    if (band == 0) {
        if (ch == 14) return 2484;
        if (ch >= 1 && ch <= 13) return 2407 + 5 * ch;
    } else if (band == 1) {
        if (ch >= 1 && ch <= 200) return 5000 + 5 * ch;
    } else if (band == 2) {
        if (ch >= 1 && ch <= 233) return 5950 + 5 * ch;
    }
    return -1;
}

int radio_primary_mhz(int band, int channel) {
    if (band == 0) {
        if (channel == 14) return 2484;
        if (channel >= 1 && channel <= 13) return 2407 + 5 * channel;
        return -1;
    }
    if (band == 1) {
        if (!primary_5(channel)) return -1;
        return 5000 + 5 * channel;
    }
    if (band == 2) {
        if (channel == 2) return 5935;
        if (channel >= 1 && channel <= 233 && (channel % 4) == 1) return 5950 + 5 * channel;
        return -1;
    }
    return -1;
}

static int classify(int mhz, int *band, int *ch) {
    if (mhz >= 58320) return 0;
    if (mhz == 2484) {
        *band = 0;
        *ch = 14;
        return 1;
    }
    if (mhz >= 2412 && mhz <= 2472 && (mhz - 2412) % 5 == 0) {
        *band = 0;
        *ch = (mhz - 2412) / 5 + 1;
        return 1;
    }
    if (mhz > 5000 && mhz < 5925 && (mhz - 5000) % 5 == 0) {
        int c = (mhz - 5000) / 5;
        if (primary_5(c)) {
            *band = 1;
            *ch = c;
            return 1;
        }
        return 0;
    }
    if (mhz == 5935) {
        *band = 2;
        *ch = 2;
        return 1;
    }
    if (mhz >= 5955 && mhz <= 7115 && (mhz - 5950) % 5 == 0) {
        int c = (mhz - 5950) / 5;
        if (c >= 1 && c <= 233 && (c % 4) == 1) {
            *band = 2;
            *ch = c;
            return 1;
        }
    }
    return 0;
}

static int band_of_mhz(int mhz) {
    if (mhz < 3000) return 0;
    if (mhz < 5925) return 1;
    return 2;
}

static int centre80_5(int primary, int *cen_mhz) {
    static const int rows[][3] = {
        {36, 48, 42}, {52, 64, 58}, {100, 112, 106}, {116, 128, 122},
        {132, 144, 138}, {149, 161, 155}, {165, 177, 171}
    };
    int i;
    for (i = 0; i < 7; i++) {
        if (primary >= rows[i][0] && primary <= rows[i][1]) {
            *cen_mhz = 5000 + 5 * rows[i][2];
            return 1;
        }
    }
    return 0;
}

static int centre160_5(int primary, int *cen_mhz) {
    if (primary >= 36 && primary <= 64) {
        *cen_mhz = 5250;
        return 1;
    }
    if (primary >= 100 && primary <= 128) {
        *cen_mhz = 5570;
        return 1;
    }
    if (primary >= 149 && primary <= 177) {
        *cen_mhz = 5815;
        return 1;
    }
    return 0;
}

static int centre80_6(int ch, int *cen_mhz) {
    int start;
    int cen;
    if (ch < 1 || ch > 233 || (ch % 4) != 1) return 0;
    start = ((ch - 1) / 16) * 16 + 1;
    cen = start + 6;
    *cen_mhz = 5950 + 5 * cen;
    return 1;
}

static int centre160_6(int ch, int *cen_mhz) {
    int start;
    int cen;
    if (ch < 1 || ch > 233 || (ch % 4) != 1) return 0;
    start = ((ch - 1) / 32) * 32 + 1;
    cen = start + 14;
    *cen_mhz = 5950 + 5 * cen;
    return 1;
}

static int is_80_centre(int band, int mhz, int *ch_out) {
    if (band == 1) {
        static const int mhzs[] = {5210, 5290, 5530, 5610, 5690, 5775, 5855};
        static const int chs[] = {42, 58, 106, 122, 138, 155, 171};
        int i;
        for (i = 0; i < 7; i++) {
            if (mhzs[i] == mhz) {
                if (ch_out) *ch_out = chs[i];
                return 1;
            }
        }
        return 0;
    }
    if (band == 2) {
        int ch;
        if (mhz < 5950 || (mhz - 5950) % 5 != 0) return 0;
        ch = (mhz - 5950) / 5;
        if (ch < 1 || ch > 233) return 0;
        if (((ch - 7) % 16) != 0) return 0;
        if (ch_out) *ch_out = ch;
        return 1;
    }
    return 0;
}

static int on_320(int which, int mhz) {
    static const int a[] = {6105, 6425, 6745};
    static const int b[] = {6265, 6585, 6905};
    const int *p = which == 1 ? a : b;
    int i;
    for (i = 0; i < 3; i++) {
        if (p[i] == mhz) return 1;
    }
    return 0;
}

static int contains_primary(int primary_mhz, int centre_mhz) {
    int d = primary_mhz - centre_mhz;
    if (d < 0) d = -d;
    return d <= 150;
}

static int label_code(const char *s) {
    if (s == NULL || s[0] == 0 || strcmp(s, "unknown") == 0) return 0;
    if (strcmp(s, "20") == 0) return 1;
    if (strcmp(s, "40") == 0) return 2;
    if (strcmp(s, "80") == 0) return 4;
    if (strcmp(s, "160") == 0) return 5;
    if (strcmp(s, "80+80") == 0) return 6;
    if (strcmp(s, "320") == 0) return -320;
    if (strcmp(s, "5") == 0) return 9;
    if (strcmp(s, "10") == 0) return 10;
    if (strcmp(s, "1") == 0) return 11;
    if (strcmp(s, "2") == 0) return 12;
    if (strcmp(s, "4") == 0) return 13;
    if (strcmp(s, "8") == 0) return 14;
    if (strcmp(s, "16") == 0) return 15;
    if (strcmp(s, "2160") == 0) return 16;
    if (strcmp(s, "4320") == 0) return 17;
    if (strcmp(s, "6480") == 0) return 18;
    if (strcmp(s, "8640") == 0) return 19;
    if (strcmp(s, "2160+2160") == 0) return 20;
    if (strcmp(s, "4320+4320") == 0) return 21;
    return -1;
}

static int centre_mhz_of(int has_k, int64_t khz, int has_m, int64_t mhz, int *out, int *known) {
    if (has_k) {
        if (khz < 0 || khz > 0xffffffffll) return -1;
        if (khz % 1000 != 0) {
            *known = 1;
            *out = -1;
            return 0;
        }
        *known = 1;
        *out = (int)(khz / 1000);
        return 0;
    }
    if (has_m) {
        *known = 1;
        *out = (int)mhz;
        return 0;
    }
    *known = 0;
    *out = 0;
    return 0;
}

static void set_khz(RadioEnc *out, int primary_mhz, int escape, int c0_known, int c0, int c1_known, int c1) {
    if (escape) {
        if (out->freq_khz == 0 && primary_mhz > 0) out->freq_khz = (uint32_t)primary_mhz * 1000u;
        out->c0_khz = c0_known && c0 > 0 ? (uint32_t)c0 * 1000u : 0;
        out->c1_khz = c1_known && c1 > 0 ? (uint32_t)c1 * 1000u : 0;
        if (c0_known && c0 < 0) out->c0_khz = 0;
        if (c1_known && c1 < 0) out->c1_khz = 0;
    } else {
        out->c0_khz = 0;
        out->c1_khz = 0;
    }
    out->escape = escape;
}

int radio_encode(
    int64_t freq_khz_in, int has_freq_khz,
    int64_t freq_mhz_in, int has_freq_mhz,
    int64_t c0_mhz_in, int has_c0m,
    int64_t c1_mhz_in, int has_c1m,
    int64_t c0_khz_in, int has_c0k,
    int64_t c1_khz_in, int has_c1k,
    int64_t width_khz_in, int has_wk,
    const char *width_label,
    int width_is_int, int width_int,
    RadioEnc *out) {
    int mhz = 0;
    int have_exact = 0;
    int standard = 0;
    int band = 0;
    int ch = 0;
    int primary = -1;
    int c0 = 0, c1 = 0, c0_known = 0, c1_known = 0;
    int code = 0;
    int escape = 0;
    int seg2 = 0;
    uint32_t width_khz = 0;
    if (out == NULL) return -1;
    memset(out, 0, sizeof(*out));
    if (has_freq_khz) {
        if (freq_khz_in < 0 || freq_khz_in > 0xffffffffll) return -1;
        out->freq_khz = (uint32_t)freq_khz_in;
        if (freq_khz_in % 1000 == 0) {
            mhz = (int)(freq_khz_in / 1000);
            have_exact = 1;
        }
    } else if (has_freq_mhz) {
        if (freq_mhz_in < 0 || freq_mhz_in > 4294967) return -1;
        mhz = (int)freq_mhz_in;
        out->freq_khz = (uint32_t)mhz * 1000u;
        have_exact = 1;
    }
    if (have_exact) standard = classify(mhz, &band, &ch);
    if (standard && mhz >= 58320) standard = 0;
    if (standard) {
        primary = mhz;
        escape = 0;
    } else if (have_exact || has_freq_khz) {
        band = have_exact ? band_of_mhz(mhz) : 2;
        ch = 0;
        escape = 1;
        primary = have_exact ? mhz : -1;
    }
    if (centre_mhz_of(has_c0k, c0_khz_in, has_c0m, c0_mhz_in, &c0, &c0_known) != 0) return -1;
    if (centre_mhz_of(has_c1k, c1_khz_in, has_c1m, c1_mhz_in, &c1, &c1_known) != 0) return -1;
    if (width_is_int) {
        int a = width_int;
        if (a < -1 || a > 5) code = 0;
        else if (a == -1 || a == 0) code = a == 0 ? 1 : 0;
        else if (a == 1) {
            if (c0_known && primary > 0 && c0 < primary) code = 3;
            else code = 2;
        } else if (a == 2) code = 4;
        else if (a == 3) code = 5;
        else if (a == 4) code = 6;
        else code = -320;
    } else if ((width_label == NULL || width_label[0] == 0) && has_wk) {
        code = 255;
        if (width_khz_in < 0 || width_khz_in > 0xffffffffll) return -1;
        width_khz = (uint32_t)width_khz_in;
    } else {
        int lc = label_code(width_label);
        if (lc == -1) {
            code = 255;
            width_khz = have_exact ? (uint32_t)mhz * 1000u : 0;
        } else {
            code = lc;
        }
    }
    if (code == 1 || code == 9 || code == 10) {
        if (c0_known && primary > 0 && c0 != primary) escape = 1;
        if (!standard) escape = 1;
    } else if (code == 2 || code == 3) {
        if (!c0_known) {
            code = 2;
            if (!standard) escape = 1;
        } else if (primary > 0 && c0 == primary + 10) code = 2;
        else if (primary > 0 && c0 == primary - 10) code = 3;
        else {
            code = (c0_known && primary > 0 && c0 < primary) ? 3 : 2;
            escape = 1;
        }
    } else if (code == 4 || code == 5) {
        int derived = 0;
        int ok = 0;
        if (standard && band == 1) ok = code == 4 ? centre80_5(ch, &derived) : centre160_5(ch, &derived);
        else if (standard && band == 2 && ch != 2) ok = code == 4 ? centre80_6(ch, &derived) : centre160_6(ch, &derived);
        if (!ok || (c0_known && c0 != derived)) escape = 1;
    } else if (code == 6) {
        int derived = 0;
        int seg_ch = 0;
        int ok0 = 0;
        if (standard && band == 1) ok0 = centre80_5(ch, &derived);
        else if (standard && band == 2 && ch != 2) ok0 = centre80_6(ch, &derived);
        if (!ok0 || !c0_known || c0 != derived || !c1_known || !is_80_centre(band, c1, &seg_ch) || seg_ch > 255) {
            escape = 1;
            if (c1_known && is_80_centre(band, c1, &seg_ch) && seg_ch <= 255) seg2 = seg_ch;
            else seg2 = 0;
        } else {
            seg2 = seg_ch;
        }
    } else if (code == -320) {
        int which = 0;
        if (c0_known && c0 > 0 && on_320(1, c0)) which = 7;
        else if (c0_known && c0 > 0 && on_320(2, c0)) which = 8;
        if (which == 0) {
            code = 255;
            width_khz = 320000;
            escape = 1;
        } else if (!(primary > 0 && contains_primary(primary, c0))) {
            code = which;
            escape = 1;
        } else {
            code = which;
        }
    } else if (code >= 11 && code <= 15) {
        if (!standard) escape = 1;
        if (c0_known && primary > 0 && c0 != primary) escape = 1;
    } else if (code >= 16 && code <= 21) {
        escape = 1;
    } else if (code == 255) {
        if (width_khz == 0 && has_wk) {
            if (width_khz_in < 0 || width_khz_in > 0xffffffffll) return -1;
            width_khz = (uint32_t)width_khz_in;
        }
    }
    if (code == 0) {
        /* unknown width does not by itself escape */
    }
    if (!standard) escape = 1;
    if (have_exact && mhz >= 58320) escape = 1;
    out->band = band & 3;
    out->channel = standard ? ch : 0;
    if (!standard) out->channel = 0;
    out->width = code < 0 ? 0 : code;
    out->seg2 = code == 6 ? seg2 : 0;
    out->width_khz = out->width == 255 ? width_khz : 0;
    if (escape) out->freq_khz = out->freq_khz;
    set_khz(out, primary, escape, c0_known, c0, c1_known, c1);
    if (!escape) out->freq_khz = 0;
    return 0;
}

int radio_width_text(int code, char *buf, int cap) {
    const char *label = NULL;
    if (buf == NULL || cap < 8) return 0;
    buf[0] = 0;
    switch (code) {
        case 0: return 0;
        case 1: label = "20"; break;
        case 2: label = "40"; break;
        case 3: label = "40"; break;
        case 4: label = "80"; break;
        case 5: label = "160"; break;
        case 6: label = "80+80"; break;
        case 7: label = "320"; break;
        case 8: label = "320"; break;
        case 9: label = "5"; break;
        case 10: label = "10"; break;
        case 11: label = "1"; break;
        case 12: label = "2"; break;
        case 13: label = "4"; break;
        case 14: label = "8"; break;
        case 15: label = "16"; break;
        case 16: label = "2160"; break;
        case 17: label = "4320"; break;
        case 18: label = "6480"; break;
        case 19: label = "8640"; break;
        case 20: label = "2160+2160"; break;
        case 21: label = "4320+4320"; break;
        case 255: return 0;
        default:
            if (code >= 22 && code <= 254) {
                snprintf(buf, (size_t)cap, "reserved %d", code);
                return 1;
            }
            return 0;
    }
    snprintf(buf, (size_t)cap, "%s", label);
    return 1;
}

int radio_derived_centres(int band, int channel, int width, int seg2, int *c0_mhz, int *c1_mhz) {
    int primary = radio_primary_mhz(band, channel);
    int c0 = 0;
    int c1 = 0;
    int has1 = 0;
    if (c0_mhz) *c0_mhz = 0;
    if (c1_mhz) *c1_mhz = 0;
    if (primary < 0) return 0;
    if (width == 1 || width == 9 || width == 10 || (width >= 11 && width <= 15)) c0 = primary;
    else if (width == 2) c0 = primary + 10;
    else if (width == 3) c0 = primary - 10;
    else if (width == 4) {
        if (band == 1) {
            if (!centre80_5(channel, &c0)) return 0;
        } else if (band == 2) {
            if (!centre80_6(channel, &c0)) return 0;
        } else return 0;
    } else if (width == 5) {
        if (band == 1) {
            if (!centre160_5(channel, &c0)) return 0;
        } else if (band == 2) {
            if (!centre160_6(channel, &c0)) return 0;
        } else return 0;
    } else if (width == 6) {
        if (band == 1) {
            if (!centre80_5(channel, &c0)) return 0;
        } else if (band == 2) {
            if (!centre80_6(channel, &c0)) return 0;
        } else return 0;
        c1 = mhz_channel_number(band, seg2);
        has1 = c1 > 0;
    } else if (width == 7 || width == 8) {
        static const int a[] = {6105, 6425, 6745};
        static const int b[] = {6265, 6585, 6905};
        const int *p = width == 7 ? a : b;
        int i;
        for (i = 0; i < 3; i++) {
            if (contains_primary(primary, p[i])) {
                c0 = p[i];
                break;
            }
        }
        if (c0 == 0) return 0;
    } else {
        return 0;
    }
    if (c0_mhz) *c0_mhz = c0;
    if (has1 && c1_mhz) *c1_mhz = c1;
    return 1;
}
