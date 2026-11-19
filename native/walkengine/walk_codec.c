#include "walk_codec.h"

#include "walk_crc.h"

#include <ctype.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static char *dup_str_local(const char *s);
static int val_add_kid(Val *parent, Val *child);
static int decode_bssid(const Field *fields, int nfields, const uint8_t *p, int n, int *io, Val **out);

static int hex_nibble(char c) {
    if (c >= '0' && c <= '9') return c - '0';
    if (c >= 'a' && c <= 'f') return c - 'a' + 10;
    if (c >= 'A' && c <= 'F') return c - 'A' + 10;
    return -1;
}

static int parse_mac(const char *text, uint8_t out[6]) {
    int n = 0;
    int i;
    if (text == NULL) return -1;
    for (i = 0; text[i] && n < 6; i++) {
        int hi, lo;
        if (text[i] == ':' || text[i] == '-') continue;
        hi = hex_nibble(text[i]);
        lo = hex_nibble(text[i + 1]);
        if (hi < 0 || lo < 0) return -1;
        out[n++] = (uint8_t)((hi << 4) | lo);
        i++;
    }
    return n == 6 && text[i] == 0 ? 0 : -1;
}

static char *mac_text(const uint8_t mac[6]) {
    char *s = (char *)malloc(18);
    if (s == NULL) return NULL;
    snprintf(s, 18, "%02x:%02x:%02x:%02x:%02x:%02x", mac[0], mac[1], mac[2], mac[3], mac[4], mac[5]);
    return s;
}

static int64_t as_i64(const Val *v, int *ok) {
    if (v == NULL) {
        *ok = 0;
        return 0;
    }
    if (v->tag == BAG_I32 || v->tag == BAG_I64 || v->tag == BAG_BOOL) {
        *ok = 1;
        return v->i;
    }
    if (v->tag == BAG_F64) {
        *ok = 1;
        return (int64_t)v->d;
    }
    *ok = 0;
    return 0;
}

static double as_f64(const Val *v, int *ok) {
    if (v == NULL) {
        *ok = 0;
        return 0;
    }
    if (v->tag == BAG_F64) {
        *ok = 1;
        return v->d;
    }
    if (v->tag == BAG_I32 || v->tag == BAG_I64 || v->tag == BAG_BOOL) {
        *ok = 1;
        return (double)v->i;
    }
    *ok = 0;
    return 0;
}

static const char *as_str(const Val *v) {
    if (v != NULL && v->tag == BAG_STR) return v->s != NULL ? v->s : "";
    return NULL;
}

static int hex_decode(const char *text, uint8_t **out, int *out_len) {
    int n;
    int i;
    uint8_t *raw;
    if (text == NULL) return -1;
    n = (int)strlen(text);
    if (n % 2 != 0) return -1;
    raw = (uint8_t *)malloc((size_t)(n / 2) + 1);
    if (raw == NULL) return -1;
    for (i = 0; i < n; i += 2) {
        int hi = hex_nibble(text[i]);
        int lo = hex_nibble(text[i + 1]);
        if (hi < 0 || lo < 0) {
            free(raw);
            return -1;
        }
        raw[i / 2] = (uint8_t)((hi << 4) | lo);
    }
    *out = raw;
    *out_len = n / 2;
    return 0;
}

static char *hex_encode(const uint8_t *p, int n) {
    static const char *hexd = "0123456789abcdef";
    char *s = (char *)malloc((size_t)n * 2 + 1);
    int i;
    if (s == NULL) return NULL;
    for (i = 0; i < n; i++) {
        s[i * 2] = hexd[p[i] >> 4];
        s[i * 2 + 1] = hexd[p[i] & 0xf];
    }
    s[n * 2] = 0;
    return s;
}

static int write_bits(Buf *b, const uint8_t *bits, int nfields) {
    int nbytes = (nfields + 7) / 8;
    return buf_bytes(b, bits, nbytes);
}

static int read_bits(const uint8_t *p, int n, int *io, int nfields, uint8_t **out) {
    int nbytes = (nfields + 7) / 8;
    uint8_t *bits;
    if (*io > n || nbytes > n - *io) return -1;
    bits = (uint8_t *)malloc((size_t)nbytes + 1);
    if (bits == NULL) return -1;
    memcpy(bits, p + *io, (size_t)nbytes);
    *io += nbytes;
    *out = bits;
    return 0;
}

static int bit_on(const uint8_t *bits, int i) {
    return (bits[i / 8] >> (i % 8)) & 1;
}

static Val *val_i32(int64_t v) {
    Val *out = val_new(BAG_I32);
    if (out != NULL) out->i = v;
    return out;
}

static Val *val_i64(int64_t v) {
    Val *out = val_new(BAG_I64);
    if (out != NULL) out->i = v;
    return out;
}

static Val *val_f64(double v) {
    Val *out = val_new(BAG_F64);
    if (out != NULL) out->d = v;
    return out;
}

static Val *val_bool(int v) {
    Val *out = val_new(BAG_BOOL);
    if (out != NULL) out->i = v ? 1 : 0;
    return out;
}

static Val *val_str(const char *s) {
    Val *out = val_new(BAG_STR);
    if (out == NULL) return NULL;
    out->s = dup_str_local(s);
    if (out->s == NULL) {
        val_free(out);
        return NULL;
    }
    return out;
}

static char *dup_str_local(const char *s) {
    size_t n = strlen(s);
    char *out = (char *)malloc(n + 1);
    if (out == NULL) return NULL;
    memcpy(out, s, n + 1);
    return out;
}

static int map_put(Val *map, const char *key, Val *value) {
    Val *k;
    if (map == NULL || map->tag != BAG_MAP || value == NULL) return -1;
    k = val_str(key);
    if (k == NULL) return -1;
    if (val_add_kid(map, k) != 0) {
        val_free(k);
        return -1;
    }
    if (val_add_kid(map, value) != 0) {
        val_free(value);
        return -1;
    }
    return 0;
}

static int val_add_kid(Val *parent, Val *child) {
    Val **next = (Val **)realloc(parent->kids, (size_t)(parent->nkids + 1) * sizeof(Val *));
    if (next == NULL) return -1;
    parent->kids = next;
    parent->kids[parent->nkids++] = child;
    return 0;
}

static int encode_fields(const Field *fields, int nfields, const Val *map, Buf *b);
static int decode_fields(const Field *fields, int nfields, const uint8_t *p, int n, int *io, Val **out);

static int encode_one(const Field *field, const Val *value, Buf *b);

static int compact_name(const char *name) {
    static const char *names[] = {
        "bssid", "rssi", "freq_mhz", "ssid", "channel_width", "center_freq0_mhz",
        "center_freq1_mhz", "capabilities", "ies", "rtt", NULL
    };
    int i;
    for (i = 0; names[i] != NULL; i++) {
        if (strcmp(name, names[i]) == 0) return 1;
    }
    return 0;
}

static int channel_of(int mhz, int *band, int *escape) {
    *escape = 0;
    if (mhz == 2484) {
        *band = 0;
        return 14;
    }
    if (mhz >= 2412 && mhz <= 2472 && (mhz - 2412) % 5 == 0) {
        *band = 0;
        return (mhz - 2412) / 5 + 1;
    }
    if (mhz >= 5000 && mhz <= 5924 && (mhz - 5000) % 5 == 0) {
        *band = 1;
        return (mhz - 5000) / 5;
    }
    if (mhz == 5935) {
        *band = 3;
        *escape = 1;
        return 2;
    }
    if (mhz >= 5955 && (mhz - 5950) % 5 == 0) {
        int ch = (mhz - 5950) / 5;
        if (ch >= 1 && ch <= 233) {
            *band = 2;
            return ch;
        }
    }
    *band = 3;
    *escape = 1;
    return 0;
}

static int freq_of(int band, int channel) {
    if (band == 0) {
        if (channel == 14) return 2484;
        if (channel >= 1 && channel <= 13) return 2407 + 5 * channel;
    } else if (band == 1) {
        if (channel >= 1 && channel <= 196) return 5000 + 5 * channel;
    } else if (band == 2) {
        if (channel >= 1 && channel <= 233) return 5950 + 5 * channel;
    }
    return 0;
}

static int width_code(const char *label) {
    if (label == NULL || label[0] == 0 || strcmp(label, "20") == 0) return 0;
    if (strcmp(label, "40") == 0) return 1;
    if (strcmp(label, "80") == 0) return 2;
    if (strcmp(label, "80+80") == 0) return 3;
    if (strcmp(label, "160") == 0) return 4;
    if (strcmp(label, "320") == 0) return 5;
    return 255;
}

static const char *width_label(int code) {
    switch (code) {
        case 0: return "20";
        case 1: return "40";
        case 2: return "80";
        case 3: return "80+80";
        case 4: return "160";
        case 5: return "320";
        default: return NULL;
    }
}

static int encode_bytes(const Field *field, const Val *value, Buf *b) {
    if (strcmp(field->unit, "i64") == 0) {
        int ok = 0;
        int64_t n = as_i64(value, &ok);
        uint8_t raw[8];
        int i;
        if (!ok) return -1;
        for (i = 0; i < 8; i++) raw[i] = (uint8_t)((uint64_t)n >> (8 * i));
        if (buf_u32(b, 8) != 0) return -1;
        return buf_bytes(b, raw, 8);
    }
    if (strcmp(field->unit, "hex") == 0) {
        const char *text = as_str(value);
        uint8_t *raw = NULL;
        int n = 0;
        int rc;
        if (text == NULL) return -1;
        if (hex_decode(text, &raw, &n) != 0) return -1;
        rc = buf_u32(b, (uint32_t)n);
        if (rc == 0) rc = buf_bytes(b, raw, n);
        free(raw);
        return rc;
    }
    {
        const char *text = as_str(value);
        int n;
        if (text == NULL) return -1;
        n = (int)strlen(text);
        if (buf_u32(b, (uint32_t)n) != 0) return -1;
        return buf_bytes(b, text, n);
    }
}

static int encode_one(const Field *field, const Val *value, Buf *b) {
    int ok = 0;
    if (strcmp(field->type, "object") == 0) {
        if (value->tag != BAG_MAP) return -1;
        return encode_fields(field->kids, field->nkids, value, b);
    }
    if (strcmp(field->type, "list") == 0) {
        int i;
        if (value->tag != BAG_LIST) return -1;
        if (buf_u32(b, (uint32_t)value->nkids) != 0) return -1;
        if (strcmp(field->unit, "object") == 0) {
            for (i = 0; i < value->nkids; i++) {
                if (value->kids[i]->tag != BAG_MAP) return -1;
                if (encode_fields(field->kids, field->nkids, value->kids[i], b) != 0) return -1;
            }
            return 0;
        }
        if (field->nkids != 1) return -1;
        for (i = 0; i < value->nkids; i++) {
            if (encode_one(&field->kids[0], value->kids[i], b) != 0) return -1;
        }
        return 0;
    }
    if (strcmp(field->type, "u8") == 0 || strcmp(field->type, "i8") == 0) {
        int64_t n;
        if (strcmp(field->unit, "bool") == 0) n = val_truth(value) ? 1 : 0;
        else n = as_i64(value, &ok);
        if (strcmp(field->unit, "bool") != 0 && !ok) return -1;
        return buf_u8(b, (unsigned)(n & 0xff));
    }
    if (strcmp(field->type, "u16") == 0 || strcmp(field->type, "i16") == 0) {
        int64_t n = as_i64(value, &ok);
        if (!ok) return -1;
        return buf_u16(b, (unsigned)(n & 0xffff));
    }
    if (strcmp(field->type, "u32") == 0 || strcmp(field->type, "i32") == 0) {
        int64_t n = as_i64(value, &ok);
        if (!ok) return -1;
        return buf_u32(b, (uint32_t)n);
    }
    if (strcmp(field->type, "f32") == 0) {
        float f = (float)as_f64(value, &ok);
        uint32_t bits = 0;
        if (!ok) return -1;
        memcpy(&bits, &f, 4);
        return buf_u32(b, bits);
    }
    if (strcmp(field->type, "f64") == 0) {
        double d = as_f64(value, &ok);
        if (!ok) return -1;
        return buf_f64(b, d);
    }
    if (strcmp(field->type, "bytes") == 0) return encode_bytes(field, value, b);
    return -1;
}

static int tail_count(const Field *fields, int nfields) {
    int i, n = 0;
    for (i = 0; i < nfields; i++) {
        if (!compact_name(fields[i].name)) n++;
    }
    return n;
}

static int encode_ies(const Val *ies, Buf *b) {
    int i;
    if (ies == NULL) return buf_u32(b, 0xffffffffu);
    if (ies->tag != BAG_LIST) return -1;
    if (buf_u32(b, (uint32_t)ies->nkids) != 0) return -1;
    for (i = 0; i < ies->nkids; i++) {
        Val *item = ies->kids[i];
        int ok = 0;
        int64_t id = as_i64(val_map_get(item, "id"), &ok);
        const char *hex = as_str(val_map_get(item, "hex"));
        uint8_t *raw = NULL;
        int n = 0;
        if (!ok || hex == NULL) return -1;
        if (hex_decode(hex, &raw, &n) != 0) return -1;
        if (n > 65535) {
            free(raw);
            return -1;
        }
        if (buf_u16(b, (unsigned)(id & 0xffff)) != 0 || buf_u16(b, (unsigned)n) != 0 || buf_bytes(b, raw, n) != 0) {
            free(raw);
            return -1;
        }
        free(raw);
    }
    return 0;
}

static int encode_rtt(const Field *rtt_field, const Val *rtt, Buf *b) {
    if (rtt == NULL) return buf_u8(b, 0);
    if (buf_u8(b, 1) != 0) return -1;
    return encode_fields(rtt_field->kids, rtt_field->nkids, rtt, b);
}

static const Field *find_field(const Field *fields, int n, const char *name) {
    int i;
    for (i = 0; i < n; i++) {
        if (strcmp(fields[i].name, name) == 0) return &fields[i];
    }
    return NULL;
}

static int encode_bssid(const Field *fields, int nfields, const Val *map, Buf *b) {
    uint8_t mac[6];
    int ok = 0;
    int mhz = (int)as_i64(val_map_get(map, "freq_mhz"), &ok);
    int rssi = (int)as_i64(val_map_get(map, "rssi"), &ok);
    int band = 3;
    int escape = 1;
    int channel = 0;
    int code;
    int64_t center0 = 0;
    int64_t center1 = 0;
    int has0 = 0;
    int has1 = 0;
    const char *ssid;
    const char *caps;
    const char *width;
    const Field *rtt_field;
    uint8_t *tail_bits;
    int tails;
    int ti;
    int bit_i;
    if (!ok && val_map_get(map, "freq_mhz") == NULL) mhz = 0;
    ok = 0;
    if (parse_mac(as_str(val_map_get(map, "bssid")), mac) != 0) return -1;
    rssi = (int)as_i64(val_map_get(map, "rssi"), &ok);
    if (!ok) rssi = 0;
    if (val_map_get(map, "freq_mhz") != NULL) {
        ok = 0;
        mhz = (int)as_i64(val_map_get(map, "freq_mhz"), &ok);
        if (!ok) return -1;
        channel = channel_of(mhz, &band, &escape);
    }
    width = as_str(val_map_get(map, "channel_width"));
    code = width_code(width);
    center0 = as_i64(val_map_get(map, "center_freq0_mhz"), &has0);
    center1 = as_i64(val_map_get(map, "center_freq1_mhz"), &has1);
    if (code == 255 || (has0 && center0 != mhz) || (has1 && center1 != 0)) escape = 1;
    if (escape) band = 3;
    if (buf_bytes(b, mac, 6) != 0) return -1;
    ssid = as_str(val_map_get(map, "ssid"));
    if (ssid == NULL) {
        if (buf_u8(b, 255) != 0) return -1;
    } else {
        int n = (int)strlen(ssid);
        if (n > 254) return -1;
        if (buf_u8(b, (unsigned)n) != 0 || buf_bytes(b, ssid, n) != 0) return -1;
    }
    if (buf_u8(b, (unsigned)(rssi & 0xff)) != 0) return -1;
    if (buf_u8(b, (unsigned)(channel & 0xff)) != 0) return -1;
    {
        /* Band is two flag bits, then the width byte, then pad to the next byte. */
        unsigned width_bits = (unsigned)(code & 0xff);
        unsigned band_bits = (unsigned)(band & 3);
        uint8_t packed[2];
        packed[0] = (uint8_t)(band_bits | ((width_bits & 0x3fu) << 2));
        packed[1] = (uint8_t)((width_bits >> 6) & 3u);
        if (buf_bytes(b, packed, 2) != 0) return -1;
    }
    if (escape) {
        unsigned raw = code == 255 ? 255u : (unsigned)code;
        if (!has0) center0 = mhz;
        if (!has1) center1 = 0;
        if (buf_u16(b, (unsigned)(mhz & 0xffff)) != 0) return -1;
        if (buf_u16(b, (unsigned)(center0 & 0xffff)) != 0) return -1;
        if (buf_u16(b, (unsigned)(center1 & 0xffff)) != 0) return -1;
        if (buf_u8(b, raw) != 0) return -1;
    }
    caps = as_str(val_map_get(map, "capabilities"));
    if (caps == NULL) {
        if (buf_u16(b, 65535) != 0) return -1;
    } else {
        int n = (int)strlen(caps);
        if (n > 65534) return -1;
        if (buf_u16(b, (unsigned)n) != 0 || buf_bytes(b, caps, n) != 0) return -1;
    }
    if (encode_ies(val_map_get(map, "ies"), b) != 0) return -1;
    rtt_field = find_field(fields, nfields, "rtt");
    if (rtt_field == NULL) return -1;
    if (encode_rtt(rtt_field, val_map_get(map, "rtt"), b) != 0) return -1;
    tails = tail_count(fields, nfields);
    tail_bits = (uint8_t *)calloc(1, (size_t)((tails + 7) / 8 + 1));
    if (tail_bits == NULL) return -1;
    bit_i = 0;
    for (ti = 0; ti < nfields; ti++) {
        if (compact_name(fields[ti].name)) continue;
        if (val_map_get(map, fields[ti].name) != NULL) tail_bits[bit_i / 8] |= (uint8_t)(1u << (bit_i % 8));
        bit_i++;
    }
    if (write_bits(b, tail_bits, tails) != 0) {
        free(tail_bits);
        return -1;
    }
    free(tail_bits);
    for (ti = 0; ti < nfields; ti++) {
        const Val *child;
        if (compact_name(fields[ti].name)) continue;
        child = val_map_get(map, fields[ti].name);
        if (child == NULL) continue;
        if (encode_one(&fields[ti], child, b) != 0) return -1;
    }
    return 0;
}

static int encode_fields(const Field *fields, int nfields, const Val *map, Buf *b) {
    uint8_t *bits;
    int i;
    if (map->tag != BAG_MAP) return -1;
    bits = (uint8_t *)calloc(1, (size_t)((nfields + 7) / 8 + 1));
    if (bits == NULL) return -1;
    for (i = 0; i < nfields; i++) {
        if (val_map_get(map, fields[i].name) != NULL) bits[i / 8] |= (uint8_t)(1u << (i % 8));
    }
    if (write_bits(b, bits, nfields) != 0) {
        free(bits);
        return -1;
    }
    free(bits);
    for (i = 0; i < nfields; i++) {
        const Val *child = val_map_get(map, fields[i].name);
        if (child == NULL) continue;
        if (strcmp(fields[i].name, "bssids") == 0 && strcmp(fields[i].type, "list") == 0) {
            int k;
            if (child->tag != BAG_LIST) return -1;
            if (buf_u32(b, (uint32_t)child->nkids) != 0) return -1;
            for (k = 0; k < child->nkids; k++) {
                if (encode_bssid(fields[i].kids, fields[i].nkids, child->kids[k], b) != 0) return -1;
            }
            continue;
        }
        if (encode_one(&fields[i], child, b) != 0) return -1;
    }
    return 0;
}

static uint32_t take_u32(const uint8_t *p, int n, int *io, int *ok) {
    if (*io > n || 4 > n - *io) {
        *ok = 0;
        return 0;
    }
    {
        uint32_t v = (uint32_t)p[*io] | ((uint32_t)p[*io + 1] << 8) | ((uint32_t)p[*io + 2] << 16) | ((uint32_t)p[*io + 3] << 24);
        *io += 4;
        *ok = 1;
        return v;
    }
}

static int take_bytes(const uint8_t *p, int n, int *io, int len, uint8_t **out) {
    uint8_t *raw;
    if (len < 0 || *io > n || len > n - *io) return -1;
    raw = (uint8_t *)malloc((size_t)len + 1);
    if (raw == NULL) return -1;
    memcpy(raw, p + *io, (size_t)len);
    *io += len;
    *out = raw;
    return 0;
}

static int decode_one(const Field *field, const uint8_t *p, int n, int *io, Val **out);

static int decode_bssid(const Field *fields, int nfields, const uint8_t *p, int n, int *io, Val **out);

static int decode_fields(const Field *fields, int nfields, const uint8_t *p, int n, int *io, Val **out) {
    uint8_t *bits = NULL;
    Val *map;
    int i;
    if (read_bits(p, n, io, nfields, &bits) != 0) return -1;
    map = val_new(BAG_MAP);
    if (map == NULL) {
        free(bits);
        return -1;
    }
    for (i = 0; i < nfields; i++) {
        Val *child = NULL;
        if (!bit_on(bits, i)) continue;
        if (strcmp(fields[i].name, "bssids") == 0 && strcmp(fields[i].type, "list") == 0) {
            int ok = 1;
            uint32_t count = take_u32(p, n, io, &ok);
            uint32_t k;
            Val *list;
            if (!ok) {
                free(bits);
                val_free(map);
                return -1;
            }
            list = val_new(BAG_LIST);
            if (list == NULL) {
                free(bits);
                val_free(map);
                return -1;
            }
            for (k = 0; k < count; k++) {
                Val *item = NULL;
                if (decode_bssid(fields[i].kids, fields[i].nkids, p, n, io, &item) != 0) {
                    val_free(list);
                    free(bits);
                    val_free(map);
                    return -1;
                }
                if (val_add_kid(list, item) != 0) {
                    val_free(item);
                    val_free(list);
                    free(bits);
                    val_free(map);
                    return -1;
                }
            }
            if (map_put(map, fields[i].name, list) != 0) {
                free(bits);
                val_free(map);
                return -1;
            }
            continue;
        }
        if (decode_one(&fields[i], p, n, io, &child) != 0) {
            free(bits);
            val_free(map);
            return -1;
        }
        if (map_put(map, fields[i].name, child) != 0) {
            free(bits);
            val_free(map);
            return -1;
        }
    }
    free(bits);
    *out = map;
    return 0;
}

static int decode_one(const Field *field, const uint8_t *p, int n, int *io, Val **out) {
    int i = *io;
    if (strcmp(field->type, "object") == 0) return decode_fields(field->kids, field->nkids, p, n, io, out);
    if (strcmp(field->type, "list") == 0) {
        int ok = 1;
        uint32_t count = take_u32(p, n, io, &ok);
        uint32_t k;
        Val *list;
        if (!ok) return -1;
        list = val_new(BAG_LIST);
        if (list == NULL) return -1;
        for (k = 0; k < count; k++) {
            Val *child = NULL;
            if (strcmp(field->unit, "object") == 0) {
                if (decode_fields(field->kids, field->nkids, p, n, io, &child) != 0) {
                    val_free(list);
                    return -1;
                }
            } else {
                if (field->nkids != 1 || decode_one(&field->kids[0], p, n, io, &child) != 0) {
                    val_free(list);
                    return -1;
                }
            }
            if (val_add_kid(list, child) != 0) {
                val_free(child);
                val_free(list);
                return -1;
            }
        }
        *out = list;
        return 0;
    }
    if (i >= n) return -1;
    if (strcmp(field->type, "u8") == 0 || strcmp(field->type, "i8") == 0) {
        int v = p[i];
        *io = i + 1;
        if (strcmp(field->type, "i8") == 0) v = (int8_t)p[i];
        if (strcmp(field->unit, "bool") == 0) *out = val_bool(v != 0);
        else *out = val_i32(v);
        return *out == NULL ? -1 : 0;
    }
    if (strcmp(field->type, "u16") == 0 || strcmp(field->type, "i16") == 0) {
        int v;
        if (i + 2 > n) return -1;
        v = p[i] | (p[i + 1] << 8);
        *io = i + 2;
        if (strcmp(field->type, "i16") == 0) v = (int16_t)v;
        *out = val_i32(v);
        return *out == NULL ? -1 : 0;
    }
    if (strcmp(field->type, "u32") == 0 || strcmp(field->type, "i32") == 0) {
        uint32_t v;
        int ok = 1;
        v = take_u32(p, n, io, &ok);
        if (!ok) return -1;
        if (strcmp(field->type, "i32") == 0) *out = val_i32((int32_t)v);
        else if (v <= 2147483647u) *out = val_i32((int64_t)v);
        else *out = val_i64((int64_t)v);
        return *out == NULL ? -1 : 0;
    }
    if (strcmp(field->type, "f32") == 0) {
        uint32_t bits;
        float f;
        int ok = 1;
        bits = take_u32(p, n, io, &ok);
        if (!ok) return -1;
        memcpy(&f, &bits, 4);
        *out = val_f64((double)f);
        return *out == NULL ? -1 : 0;
    }
    if (strcmp(field->type, "f64") == 0) {
        uint64_t bits = 0;
        double d;
        int k;
        if (i + 8 > n) return -1;
        for (k = 0; k < 8; k++) bits |= (uint64_t)p[i + k] << (8 * k);
        memcpy(&d, &bits, 8);
        *io = i + 8;
        *out = val_f64(d);
        return *out == NULL ? -1 : 0;
    }
    if (strcmp(field->type, "bytes") == 0) {
        int ok = 1;
        uint32_t len = take_u32(p, n, io, &ok);
        uint8_t *raw = NULL;
        if (!ok || take_bytes(p, n, io, (int)len, &raw) != 0) return -1;
        if (strcmp(field->unit, "i64") == 0) {
            int64_t v = 0;
            int k;
            if (len != 8) {
                free(raw);
                return -1;
            }
            for (k = 0; k < 8; k++) v |= (int64_t)raw[k] << (8 * k);
            free(raw);
            *out = val_i64(v);
            return *out == NULL ? -1 : 0;
        }
        if (strcmp(field->unit, "hex") == 0) {
            char *text = hex_encode(raw, (int)len);
            free(raw);
            if (text == NULL) return -1;
            *out = val_new(BAG_STR);
            if (*out == NULL) {
                free(text);
                return -1;
            }
            (*out)->s = text;
            return 0;
        }
        {
            char *text = (char *)malloc((size_t)len + 1);
            if (text == NULL) {
                free(raw);
                return -1;
            }
            memcpy(text, raw, len);
            text[len] = 0;
            free(raw);
            *out = val_new(BAG_STR);
            if (*out == NULL) {
                free(text);
                return -1;
            }
            (*out)->s = text;
            return 0;
        }
    }
    return -1;
}

static int decode_ies(const uint8_t *p, int n, int *io, Val **out) {
    int ok = 1;
    uint32_t count = take_u32(p, n, io, &ok);
    uint32_t i;
    Val *list;
    if (!ok) return -1;
    if (count == 0xffffffffu) {
        *out = NULL;
        return 0;
    }
    list = val_new(BAG_LIST);
    if (list == NULL) return -1;
    for (i = 0; i < count; i++) {
        unsigned id, blen;
        uint8_t *raw = NULL;
        char *hex;
        Val *item;
        if (*io + 4 > n) {
            val_free(list);
            return -1;
        }
        id = (unsigned)(p[*io] | (p[*io + 1] << 8));
        blen = (unsigned)(p[*io + 2] | (p[*io + 3] << 8));
        *io += 4;
        if (take_bytes(p, n, io, (int)blen, &raw) != 0) {
            val_free(list);
            return -1;
        }
        hex = hex_encode(raw, (int)blen);
        free(raw);
        if (hex == NULL) {
            val_free(list);
            return -1;
        }
        item = val_new(BAG_MAP);
        if (item == NULL || map_put(item, "id", val_i32((int64_t)id)) != 0 || map_put(item, "hex", val_new(BAG_STR)) != 0) {
            free(hex);
            val_free(item);
            val_free(list);
            return -1;
        }
        item->kids[item->nkids - 1]->s = hex;
        if (val_add_kid(list, item) != 0) {
            val_free(item);
            val_free(list);
            return -1;
        }
    }
    *out = list;
    return 0;
}

static int decode_bssid(const Field *fields, int nfields, const uint8_t *p, int n, int *io, Val **out) {
    uint8_t mac[6];
    int rssi, channel, band, width;
    int escape;
    int mhz;
    int c0 = 0;
    int c1 = 0;
    int raw = 0;
    Val *map;
    char *macs;
    int ssid_len;
    int cap_len;
    Val *ies = NULL;
    const Field *rtt_field;
    int tails;
    uint8_t *bits = NULL;
    int ti;
    int bit_i;
    if (*io + 7 > n) return -1;
    memcpy(mac, p + *io, 6);
    *io += 6;
    ssid_len = p[(*io)++];
    map = val_new(BAG_MAP);
    if (map == NULL) return -1;
    macs = mac_text(mac);
    if (macs == NULL || map_put(map, "bssid", val_new(BAG_STR)) != 0) {
        free(macs);
        val_free(map);
        return -1;
    }
    map->kids[map->nkids - 1]->s = macs;
    if (ssid_len != 255) {
        uint8_t *ssid_raw = NULL;
        char *text;
        if (take_bytes(p, n, io, ssid_len, &ssid_raw) != 0) {
            val_free(map);
            return -1;
        }
        text = (char *)malloc((size_t)ssid_len + 1);
        if (text == NULL) {
            free(ssid_raw);
            val_free(map);
            return -1;
        }
        memcpy(text, ssid_raw, (size_t)ssid_len);
        text[ssid_len] = 0;
        free(ssid_raw);
        if (map_put(map, "ssid", val_new(BAG_STR)) != 0) {
            free(text);
            val_free(map);
            return -1;
        }
        map->kids[map->nkids - 1]->s = text;
    }
    if (*io + 4 > n) {
        val_free(map);
        return -1;
    }
    rssi = (int8_t)p[(*io)++];
    channel = p[(*io)++];
    {
        unsigned b0 = p[(*io)++];
        unsigned b1 = p[(*io)++];
        band = (int)(b0 & 3u);
        width = (int)(((b0 >> 2) & 0x3fu) | ((b1 & 3u) << 6));
    }
    escape = band == 3 || width == 255;
    if (escape) {
        if (*io + 7 > n) {
            val_free(map);
            return -1;
        }
        mhz = p[*io] | (p[*io + 1] << 8);
        c0 = p[*io + 2] | (p[*io + 3] << 8);
        c1 = p[*io + 4] | (p[*io + 5] << 8);
        raw = p[*io + 6];
        *io += 7;
    } else {
        mhz = freq_of(band, channel);
    }
    if (map_put(map, "rssi", val_i32(rssi)) != 0) {
        val_free(map);
        return -1;
    }
    if (map_put(map, "freq_mhz", val_i32(mhz)) != 0) {
        val_free(map);
        return -1;
    }
    if (*io + 2 > n) {
        val_free(map);
        return -1;
    }
    cap_len = p[*io] | (p[*io + 1] << 8);
    *io += 2;
    if (cap_len != 65535) {
        uint8_t *raw = NULL;
        char *text;
        if (take_bytes(p, n, io, cap_len, &raw) != 0) {
            val_free(map);
            return -1;
        }
        text = (char *)malloc((size_t)cap_len + 1);
        if (text == NULL) {
            free(raw);
            val_free(map);
            return -1;
        }
        memcpy(text, raw, (size_t)cap_len);
        text[cap_len] = 0;
        free(raw);
        if (map_put(map, "capabilities", val_new(BAG_STR)) != 0) {
            free(text);
            val_free(map);
            return -1;
        }
        map->kids[map->nkids - 1]->s = text;
    }
    {
        const char *label = width_label(escape ? raw : width);
        if (label != NULL && strcmp(label, "20") != 0 && !(escape && raw == 255)) {
            Val *w = val_str(label);
            if (w == NULL || map_put(map, "channel_width", w) != 0) {
                val_free(w);
                val_free(map);
                return -1;
            }
        }
        if (escape) {
            if (!(c0 == mhz) && map_put(map, "center_freq0_mhz", val_i32(c0)) != 0) {
                val_free(map);
                return -1;
            }
            if (c1 != 0 && map_put(map, "center_freq1_mhz", val_i32(c1)) != 0) {
                val_free(map);
                return -1;
            }
        }
    }
    if (decode_ies(p, n, io, &ies) != 0) {
        val_free(map);
        return -1;
    }
    if (ies != NULL && map_put(map, "ies", ies) != 0) {
        val_free(map);
        return -1;
    }
    if (*io >= n) {
        val_free(map);
        return -1;
    }
    if (p[(*io)++] == 1) {
        Val *rtt = NULL;
        rtt_field = find_field(fields, nfields, "rtt");
        if (rtt_field == NULL || decode_fields(rtt_field->kids, rtt_field->nkids, p, n, io, &rtt) != 0) {
            val_free(map);
            return -1;
        }
        if (map_put(map, "rtt", rtt) != 0) {
            val_free(map);
            return -1;
        }
    }
    tails = tail_count(fields, nfields);
    if (read_bits(p, n, io, tails, &bits) != 0) {
        val_free(map);
        return -1;
    }
    bit_i = 0;
    for (ti = 0; ti < nfields; ti++) {
        Val *child = NULL;
        if (compact_name(fields[ti].name)) continue;
        if (bit_on(bits, bit_i)) {
            if (decode_one(&fields[ti], p, n, io, &child) != 0) {
                free(bits);
                val_free(map);
                return -1;
            }
            if (map_put(map, fields[ti].name, child) != 0) {
                free(bits);
                val_free(map);
                return -1;
            }
        }
        bit_i++;
    }
    free(bits);
    *out = map;
    return 0;
}

int walk_encode_record(const Rec *rec, const Val *map, Buf *payload) {
    return encode_fields(rec->fields, rec->nfields, map, payload);
}

int walk_decode_record(const Rec *rec, const uint8_t *payload, int len, Val **out) {
    int i = 0;
    if (decode_fields(rec->fields, rec->nfields, payload, len, &i, out) != 0) return -1;
    /* Extra bytes after the fields do not reject a checksum-valid record. */
    (void)len;
    return 0;
}

int walk_frame(int type_code, const uint8_t *payload, int payload_len, Buf *out) {
    uint8_t type[2];
    uint32_t crc;
    type[0] = (uint8_t)type_code;
    type[1] = (uint8_t)(type_code >> 8);
    crc = walk_crc32_2(type, 2, payload, payload_len);
    if (buf_u32(out, (uint32_t)payload_len) != 0) return -1;
    if (buf_bytes(out, type, 2) != 0) return -1;
    if (buf_bytes(out, payload, payload_len) != 0) return -1;
    return buf_u32(out, crc);
}

int walk_check_frame(const uint8_t *frame, int len, int *type, const uint8_t **payload, int *payload_len) {
    uint32_t length;
    uint32_t got;
    uint32_t crc;
    if (len < 10) return -1;
    length = (uint32_t)frame[0] | ((uint32_t)frame[1] << 8) | ((uint32_t)frame[2] << 16) | ((uint32_t)frame[3] << 24);
    if ((uint64_t)length + 10u > (uint64_t)len) return -1;
    *type = frame[4] | (frame[5] << 8);
    *payload = frame + 6;
    *payload_len = (int)length;
    got = (uint32_t)frame[6 + length] | ((uint32_t)frame[7 + length] << 8) | ((uint32_t)frame[8 + length] << 16) |
        ((uint32_t)frame[9 + length] << 24);
    crc = walk_crc32_2(frame + 4, 2, frame + 6, (int)length);
    return crc == got ? 0 : -1;
}
