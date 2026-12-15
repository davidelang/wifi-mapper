#include "walk_codec.h"

#include "walk_engine.h"
#include "walk_radio.h"

#include <ctype.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static char *dup_str_local(const char *s);
static int val_add_kid(Val *parent, Val *child);
static int decode_bssid(const Field *fields, int nfields, const uint8_t *p, int n, int *io, int ranging, Val **out);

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

static int encode_fields(const Field *fields, int nfields, const Val *map, Buf *b, int fixed);
static int decode_fields(const Field *fields, int nfields, const uint8_t *p, int n, int *io, Val **out, int fixed);

static int encode_one(const Field *field, const Val *value, Buf *b, int fixed);
static int decode_one(const Field *field, const uint8_t *p, int n, int *io, Val **out, int fixed);

static const char *const BSSID_PREFIX[] = {
    "bssid", "rssi", "freq_mhz", "ssid", "channel_width", "center_freq0_mhz", "center_freq1_mhz",
    "freq_khz", "centre0_khz", "centre1_khz", "width_khz", "capabilities", "rtt", "range_uwb", "ies",
};

static int prefix_len(void) { return (int)(sizeof(BSSID_PREFIX) / sizeof(BSSID_PREFIX[0])); }

static int compact_name(const char *name) {
    int i;
    for (i = 0; i < prefix_len(); i++) {
        if (strcmp(name, BSSID_PREFIX[i]) == 0) return 1;
    }
    return 0;
}

/* The compact names, in field-list order, are the prefix layout. A different order or set fails. */
static int prefix_matches(const Field *fields, int nfields) {
    int i;
    int k = 0;
    int n = prefix_len();
    for (i = 0; i < nfields; i++) {
        if (!compact_name(fields[i].name)) continue;
        if (k >= n || strcmp(fields[i].name, BSSID_PREFIX[k]) != 0) return 0;
        k++;
    }
    return k == n;
}

static int field_known(const Field *fields, int n, const char *name) {
    int i;
    for (i = 0; i < n; i++) {
        if (strcmp(fields[i].name, name) == 0) return 1;
    }
    return 0;
}

static int reject_unknown(const Field *fields, int nfields, const Val *map) {
    int i;
    if (map == NULL || map->tag != BAG_MAP) return -1;
    for (i = 0; i + 1 < map->nkids; i += 2) {
        const char *key;
        if (map->kids[i] == NULL || map->kids[i]->tag != BAG_STR || map->kids[i]->s == NULL) return -1;
        key = map->kids[i]->s;
        if (strcmp(key, "type") == 0) continue;
        if (!field_known(fields, nfields, key)) {
            fprintf(stderr, "ENCODE FAIL unknown key %s\n", key);
            return -1;
        }
    }
    return 0;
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

static int named_type(const char *t, const char *name) { return strcmp(t, name) == 0; }

static int finite_d(double v) { return v == v && v < 1e300 && v > -1e300; }

static int64_t iround(double v) {
    if (v >= 0) return (int64_t)(v + 0.5);
    return (int64_t)(v - 0.5);
}

static double wrap180(double deg) {
    while (deg > 180.0) deg -= 360.0;
    while (deg < -180.0) deg += 360.0;
    return deg;
}

static int put_i64(Buf *b, int64_t v) {
    uint8_t raw[8];
    int i;
    for (i = 0; i < 8; i++) raw[i] = (uint8_t)((uint64_t)v >> (8 * i));
    return buf_bytes(b, raw, 8);
}

static int take_i64(const uint8_t *p, int n, int *io, int64_t *out) {
    uint64_t v = 0;
    int i;
    if (*io > n || 8 > n - *io) return -1;
    for (i = 0; i < 8; i++) v |= (uint64_t)p[*io + i] << (8 * i);
    *io += 8;
    *out = (int64_t)v;
    return 0;
}

/* Storage types from the walk research spec. The bag value is in the unit named on the field.
 * fixed records write a sentinel when the value is absent. Write-once records omit the field instead. */
static int sentinel_type(const char *t) {
    return named_type(t, "ll") || named_type(t, "cm") || named_type(t, "cmu") || named_type(t, "cdeg") ||
           named_type(t, "cdegu") || named_type(t, "q") || named_type(t, "ut") || named_type(t, "hpa") ||
           named_type(t, "ms") || named_type(t, "dt") || named_type(t, "rssi") || named_type(t, "off") ||
           named_type(t, "mac") || named_type(t, "ssid32") || named_type(t, "text") || named_type(t, "blob") ||
           named_type(t, "ns") || named_type(t, "ps") || named_type(t, "cm64") || named_type(t, "mm64") ||
           named_type(t, "mmu") || named_type(t, "hz") || named_type(t, "cdb") || named_type(t, "cms") ||
           named_type(t, "cms16") || named_type(t, "milli") || named_type(t, "centi") || named_type(t, "sec") ||
           named_type(t, "u16u") || named_type(t, "b8") || named_type(t, "b2");
}

static int write_sentinel(const Field *field, Buf *b) {
    const char *t = field->type;
    uint8_t ff[8];
    int i;
    if (named_type(t, "ll") || named_type(t, "q")) return buf_u32(b, 2147483647u);
    if (named_type(t, "cm") || named_type(t, "dt") || named_type(t, "cms") || named_type(t, "i32") || named_type(t, "sec")) {
        return buf_u32(b, 0x80000000u);
    }
    if (named_type(t, "cmu") || named_type(t, "mmu") || named_type(t, "hpa")) return buf_u32(b, 0xffffffffu);
    if (named_type(t, "cdeg") || named_type(t, "cdegu") || named_type(t, "ut") || named_type(t, "cdb") ||
        named_type(t, "cms16") || named_type(t, "milli") || named_type(t, "centi")) {
        return buf_u16(b, 0x8000u);
    }
    if (named_type(t, "rssi") || named_type(t, "i8")) return buf_u8(b, 0x80u);
    if (named_type(t, "off") || named_type(t, "u16u")) return buf_u16(b, 65535u);
    if (named_type(t, "u8")) return buf_u8(b, 0);
    if (named_type(t, "u16")) return buf_u16(b, 0);
    if (named_type(t, "u32") || named_type(t, "hz")) return buf_u32(b, 0);
    if (named_type(t, "f32")) return buf_u32(b, 0x7fc00000u);
    if (named_type(t, "f64")) {
        uint64_t nan_bits = 0x7ff8000000000000ull;
        double d;
        memcpy(&d, &nan_bits, 8);
        return buf_f64(b, d);
    }
    if (named_type(t, "mac")) {
        memset(ff, 0xff, 6);
        return buf_bytes(b, ff, 6);
    }
    if (named_type(t, "ssid32")) {
        uint8_t raw[33];
        memset(raw, 0, sizeof(raw));
        raw[0] = 255;
        return buf_bytes(b, raw, 33);
    }
    if (named_type(t, "b8")) {
        memset(ff, 0xff, 8);
        return buf_bytes(b, ff, 8);
    }
    if (named_type(t, "b2")) {
        memset(ff, 0xff, 2);
        return buf_bytes(b, ff, 2);
    }
    if (named_type(t, "text") || named_type(t, "blob")) return buf_u32(b, 0xffffffffu);
    if (named_type(t, "ms")) return put_i64(b, -1);
    if (named_type(t, "ns") || named_type(t, "ps") || named_type(t, "cm64") || named_type(t, "mm64")) {
        return put_i64(b, (int64_t)((uint64_t)1 << 63));
    }
    (void)i;
    return -1;
}

static int encode_text(const Val *value, Buf *b) {
    const char *text = as_str(value);
    int n;
    if (text == NULL) return -1;
    n = (int)strlen(text);
    if (buf_u32(b, (uint32_t)n) != 0) return -1;
    return buf_bytes(b, text, n);
}

static int encode_blob(const Val *value, Buf *b) {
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

static int encode_mac(const Val *value, Buf *b, int n) {
    uint8_t tmp[32];
    uint8_t mac[8];
    const char *text = as_str(value);
    int got = 0;
    int i;
    memset(mac, 0xff, sizeof(mac));
    if (text != NULL) {
        for (i = 0; text[i] && got < (int)sizeof(tmp); i++) {
            int hi, lo;
            if (text[i] == ':' || text[i] == '-') continue;
            hi = hex_nibble(text[i]);
            if (hi < 0) continue;
            lo = hex_nibble(text[i + 1]);
            if (lo < 0) continue;
            tmp[got++] = (uint8_t)((hi << 4) | lo);
            i++;
        }
        if (got >= n) memcpy(mac, tmp + got - n, (size_t)n);
    }
    return buf_bytes(b, mac, n);
}

static int encode_scalar(const Field *field, const Val *value, Buf *b) {
    const char *t = field->type;
    int ok = 0;
    double d;
    int64_t n;
    if (named_type(t, "text")) return encode_text(value, b);
    if (named_type(t, "ssid32")) {
        const char *text = as_str(value);
        uint8_t raw[33];
        size_t len;
        memset(raw, 0, sizeof(raw));
        if (text == NULL) {
            raw[0] = 255;
            return buf_bytes(b, raw, 33);
        }
        len = strlen(text);
        if (len > 32) len = 32;
        raw[0] = (uint8_t)len;
        if (len > 0) memcpy(raw + 1, text, len);
        return buf_bytes(b, raw, 33);
    }
    if (named_type(t, "blob")) return encode_blob(value, b);
    if (named_type(t, "mac")) return encode_mac(value, b, 6);
    if (named_type(t, "b8")) return encode_mac(value, b, 8);
    if (named_type(t, "b2")) return encode_mac(value, b, 2);
    if (named_type(t, "u8") || named_type(t, "rssi") || named_type(t, "i8")) {
        if (strcmp(field->unit, "bool") == 0) n = val_truth(value) ? 1 : 0;
        else n = as_i64(value, &ok);
        if (strcmp(field->unit, "bool") != 0 && !ok) return -1;
        return buf_u8(b, (unsigned)(n & 0xff));
    }
    d = as_f64(value, &ok);
    if (!ok || !finite_d(d)) return write_sentinel(field, b);
    if (named_type(t, "ll")) {
        int64_t v = iround(d * 1e7);
        if (v > 1800000000 || v < -1800000000) return write_sentinel(field, b);
        return buf_u32(b, (uint32_t)(int32_t)v);
    }
    if (named_type(t, "cm") || named_type(t, "cms")) {
        int64_t v = iround(named_type(t, "cm") ? d * 100.0 : d * 100.0);
        if (v > 2147483647LL || v < -2147483647LL) return write_sentinel(field, b);
        return buf_u32(b, (uint32_t)(int32_t)v);
    }
    if (named_type(t, "cmu")) {
        int64_t v;
        if (d < 0) return write_sentinel(field, b);
        v = iround(d * 100.0);
        if (v > 2147483647LL) return write_sentinel(field, b);
        return buf_u32(b, (uint32_t)(int32_t)v);
    }
    if (named_type(t, "mmu")) {
        int64_t v;
        if (d < 0) return write_sentinel(field, b);
        v = iround(d * 1000.0);
        if (v > 2147483647LL) return write_sentinel(field, b);
        return buf_u32(b, (uint32_t)(int32_t)v);
    }
    if (named_type(t, "cdeg")) {
        int64_t v = iround(wrap180(d) * 100.0);
        if (v > 18000 || v < -18000) return write_sentinel(field, b);
        return buf_u16(b, (unsigned)(int16_t)v);
    }
    if (named_type(t, "cdegu")) {
        int64_t v;
        if (d < 0) return write_sentinel(field, b);
        v = iround(d * 100.0);
        if (v > 18000) return write_sentinel(field, b);
        return buf_u16(b, (unsigned)v);
    }
    if (named_type(t, "q")) {
        int64_t v = iround(d * 1e7);
        if (v > 15000000 || v < -15000000) return write_sentinel(field, b);
        return buf_u32(b, (uint32_t)(int32_t)v);
    }
    if (named_type(t, "ut") || named_type(t, "cdb") || named_type(t, "cms16") || named_type(t, "milli") || named_type(t, "centi")) {
        double scale = named_type(t, "ut") ? 1.0 : (named_type(t, "centi") ? 100.0 : (named_type(t, "milli") ? 1000.0 : 100.0));
        int64_t v = iround(d * scale);
        if (named_type(t, "ut")) v = iround(d);
        if (v > 32767 || v < -32767) return write_sentinel(field, b);
        return buf_u16(b, (unsigned)(int16_t)v);
    }
    if (named_type(t, "hpa")) {
        int64_t v;
        if (d < 0) return write_sentinel(field, b);
        v = iround(d * 100.0);
        if (v > 2147483647LL) return write_sentinel(field, b);
        return buf_u32(b, (uint32_t)(int32_t)v);
    }
    if (named_type(t, "ms") || named_type(t, "ns") || named_type(t, "ps") || named_type(t, "cm64") || named_type(t, "mm64")) {
        int64_t v = as_i64(value, &ok);
        if (!ok) v = iround(d);
        if (named_type(t, "cm64")) v = iround(d * 100.0);
        if (named_type(t, "mm64")) v = iround(d * 1000.0);
        return put_i64(b, v);
    }
    if (named_type(t, "dt") || named_type(t, "sec") || named_type(t, "i32")) {
        int64_t v = named_type(t, "sec") ? iround(d * 1000.0) : as_i64(value, &ok);
        if (!named_type(t, "sec") && !ok) v = iround(d);
        if (v > 2147483647LL || v < -2147483647LL) return write_sentinel(field, b);
        return buf_u32(b, (uint32_t)(int32_t)v);
    }
    if (named_type(t, "off") || named_type(t, "u16u") || named_type(t, "u16")) {
        int64_t v = as_i64(value, &ok);
        if (!ok || v < 0 || v > 65535) return write_sentinel(field, b);
        return buf_u16(b, (unsigned)v);
    }
    if (named_type(t, "hz") || named_type(t, "u32")) {
        int64_t v = as_i64(value, &ok);
        if (!ok || v < 0 || v > 4294967295LL) return -1;
        return buf_u32(b, (uint32_t)v);
    }
    return -1;
}

static int encode_one(const Field *field, const Val *value, Buf *b, int fixed) {
    int ok = 0;
    if (value == NULL) {
        if (!fixed) return -1;
        if (strcmp(field->type, "object") == 0) return encode_fields(field->kids, field->nkids, NULL, b, 1);
        if (strcmp(field->type, "list") == 0) return buf_u32(b, 0);
        return write_sentinel(field, b);
    }
    if (strcmp(field->type, "object") == 0) {
        if (value->tag != BAG_MAP) return -1;
        return encode_fields(field->kids, field->nkids, value, b, fixed);
    }
    if (strcmp(field->type, "list") == 0) {
        int i;
        if (value->tag != BAG_LIST) return -1;
        if (buf_u32(b, (uint32_t)value->nkids) != 0) return -1;
        if (strcmp(field->unit, "object") == 0) {
            for (i = 0; i < value->nkids; i++) {
                if (value->kids[i]->tag != BAG_MAP) return -1;
                if (encode_fields(field->kids, field->nkids, value->kids[i], b, fixed) != 0) return -1;
            }
            return 0;
        }
        if (field->nkids != 1) return -1;
        for (i = 0; i < value->nkids; i++) {
            if (encode_one(&field->kids[0], value->kids[i], b, fixed) != 0) return -1;
        }
        return 0;
    }
    if (sentinel_type(field->type)) return encode_scalar(field, value, b);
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

static int opt_f64(const Val *map, const char *name, double *out, int *has) {
    int ok = 0;
    const Val *v = val_map_get(map, name);
    if (v == NULL) {
        *has = 0;
        *out = 0;
        return 0;
    }
    *out = as_f64(v, &ok);
    if (!ok) return -1;
    *has = 1;
    return 0;
}

/* Fixed 111-byte blank. Status 0 was never filled. Status 1 stores a distance, including zero. Status 2 was attempted with no distance.
 * has_std and has_alt are presence bytes, the same shape as the UWB accuracy flags. A missing value stays absent. A stored 0 stays 0. */
static int encode_range_blank(const Val *map, const uint8_t mac[6], Buf *b) {
    const Val *rtt = val_map_get(map, "rtt");
    const Val *uwb = val_map_get(map, "range_uwb");
    int ok = 0;
    int has = 0;
    int rtt_status = 0;
    double dist = 0, std = 0, lat = 0, lon = 0, alt = 0;
    int attempts = 0, successes = 0, mc = 0, azf = 0, resp = 0;
    int has_std = 0, has_alt = 0;
    int uwb_status = 0;
    double ud = 0, ua = 0, azi = 0, aza = 0, el = 0, ela = 0;
    int has_ua = 0, has_azi = 0, has_aza = 0, has_el = 0, has_ela = 0;
    int blank_at = b->n;
    uint8_t via[6];
    int via_on = 0;
    memset(via, 0, sizeof(via));
    if (rtt != NULL) {
        if (opt_f64(rtt, "distance_m", &dist, &has) != 0) return -1;
        rtt_status = has ? 1 : 2;
        if (opt_f64(rtt, "distance_stddev_m", &std, &has_std) != 0) return -1;
        if (val_map_get(rtt, "attempts") != NULL) {
            attempts = (int)as_i64(val_map_get(rtt, "attempts"), &ok);
            if (!ok) return -1;
        }
        if (val_map_get(rtt, "successes") != NULL) {
            successes = (int)as_i64(val_map_get(rtt, "successes"), &ok);
            if (!ok) return -1;
        }
        mc = val_truth(val_map_get(rtt, "11mc"));
        azf = val_truth(val_map_get(rtt, "11az"));
        {
            const Val *loc = val_map_get(rtt, "responder_location");
            if (loc != NULL && loc->tag == BAG_MAP && val_map_get(loc, "latitude") != NULL && val_map_get(loc, "longitude") != NULL) {
                resp = 1;
                lat = as_f64(val_map_get(loc, "latitude"), &ok);
                if (!ok) return -1;
                lon = as_f64(val_map_get(loc, "longitude"), &ok);
                if (!ok) return -1;
                if (opt_f64(loc, "altitude_m", &alt, &has_alt) != 0) return -1;
            }
        }
        {
            uint8_t parsed[6];
            const char *via_s = as_str(val_map_get(rtt, "via_bssid"));
            if (via_s != NULL && parse_mac(via_s, parsed) == 0 && memcmp(parsed, mac, 6) != 0) {
                memcpy(via, parsed, 6);
                via_on = 1;
            }
        }
    }
    if (uwb != NULL) {
        if (opt_f64(uwb, "distance_m", &ud, &has) != 0) return -1;
        uwb_status = has ? 1 : 2;
        if (opt_f64(uwb, "accuracy_m", &ua, &has_ua) != 0) return -1;
        if (opt_f64(uwb, "azimuth_deg", &azi, &has_azi) != 0) return -1;
        if (opt_f64(uwb, "azimuth_accuracy_deg", &aza, &has_aza) != 0) return -1;
        if (opt_f64(uwb, "elevation_deg", &el, &has_el) != 0) return -1;
        if (opt_f64(uwb, "elevation_accuracy_deg", &ela, &has_ela) != 0) return -1;
    }
    if (buf_u8(b, (unsigned)rtt_status) != 0 || buf_f64(b, dist) != 0 || buf_u8(b, (unsigned)has_std) != 0 || buf_f64(b, std) != 0 ||
        buf_u16(b, (unsigned)attempts) != 0 || buf_u16(b, (unsigned)successes) != 0 || buf_u8(b, (unsigned)mc) != 0 ||
        buf_u8(b, (unsigned)azf) != 0 || buf_u8(b, (unsigned)resp) != 0 || buf_f64(b, lat) != 0 || buf_f64(b, lon) != 0 ||
        buf_u8(b, (unsigned)has_alt) != 0 || buf_f64(b, alt) != 0) {
        return -1;
    }
    if (buf_u8(b, (unsigned)uwb_status) != 0 || buf_f64(b, ud) != 0 || buf_u8(b, (unsigned)has_ua) != 0 || buf_f64(b, ua) != 0 ||
        buf_u8(b, (unsigned)has_azi) != 0 || buf_f64(b, azi) != 0 || buf_u8(b, (unsigned)has_aza) != 0 || buf_f64(b, aza) != 0 ||
        buf_u8(b, (unsigned)has_el) != 0 || buf_f64(b, el) != 0 || buf_u8(b, (unsigned)has_ela) != 0 || buf_f64(b, ela) != 0) {
        return -1;
    }
    if (buf_u8(b, (unsigned)via_on) != 0 || buf_bytes(b, via, 6) != 0) return -1;
    if (b->n - blank_at != RANGE_BLANK_BYTES) return -1;
    return 0;
}

static int take_opt_i64(const Val *map, const char *name, int64_t *out, int *has) {
    int ok = 0;
    const Val *v = val_map_get(map, name);
    if (v == NULL) {
        *has = 0;
        *out = 0;
        return 0;
    }
    *out = as_i64(v, &ok);
    if (!ok) return -1;
    *has = 1;
    return 0;
}

static int encode_bssid(const Field *fields, int nfields, const Val *map, Buf *b, int ranging) {
    uint8_t mac[6];
    int ok = 0;
    int rssi;
    RadioEnc radio;
    int64_t freq_khz = 0, freq_mhz = 0, c0m = 0, c1m = 0, c0k = 0, c1k = 0, wk = 0;
    int has_fk = 0, has_fm = 0, has_c0m = 0, has_c1m = 0, has_c0k = 0, has_c1k = 0, has_wk = 0;
    const Val *width_val;
    const char *ssid;
    const char *caps;
    const char *width = NULL;
    int width_is_int = 0;
    int width_int = 0;
    uint8_t tail_bits[128];
    int tails;
    int ti;
    int bit_i;
    if (!prefix_matches(fields, nfields)) return -1;
    if (reject_unknown(fields, nfields, map) != 0) return -1;
    if (parse_mac(as_str(val_map_get(map, "bssid")), mac) != 0) return -1;
    rssi = (int)as_i64(val_map_get(map, "rssi"), &ok);
    if (!ok) rssi = 0;
    if (take_opt_i64(map, "freq_khz", &freq_khz, &has_fk) != 0) return -1;
    if (take_opt_i64(map, "freq_mhz", &freq_mhz, &has_fm) != 0) return -1;
    if (take_opt_i64(map, "center_freq0_mhz", &c0m, &has_c0m) != 0) return -1;
    if (take_opt_i64(map, "center_freq1_mhz", &c1m, &has_c1m) != 0) return -1;
    if (take_opt_i64(map, "centre0_khz", &c0k, &has_c0k) != 0) return -1;
    if (take_opt_i64(map, "centre1_khz", &c1k, &has_c1k) != 0) return -1;
    if (take_opt_i64(map, "width_khz", &wk, &has_wk) != 0) return -1;
    width_val = val_map_get(map, "channel_width");
    if (width_val != NULL && (width_val->tag == BAG_I32 || width_val->tag == BAG_I64)) {
        width_is_int = 1;
        width_int = (int)width_val->i;
    } else {
        width = as_str(width_val);
    }
    if (radio_encode(freq_khz, has_fk, freq_mhz, has_fm, c0m, has_c0m, c1m, has_c1m, c0k, has_c0k, c1k, has_c1k, wk, has_wk,
            width, width_is_int, width_int, &radio) != 0) {
        return -1;
    }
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
    if (buf_u8(b, (unsigned)(radio.channel & 0xff)) != 0) return -1;
    if (buf_u8(b, (unsigned)((radio.band & 3) | (radio.escape ? RADIO_ESCAPE_BIT : 0))) != 0) return -1;
    if (buf_u8(b, (unsigned)(radio.width & 0xff)) != 0) return -1;
    if (radio.width == 6 && buf_u8(b, (unsigned)(radio.seg2 & 0xff)) != 0) return -1;
    if (radio.width == 255 && buf_u32(b, radio.width_khz) != 0) return -1;
    if (radio.escape) {
        if (buf_u32(b, radio.freq_khz) != 0) return -1;
        if (buf_u32(b, radio.c0_khz) != 0) return -1;
        if (buf_u32(b, radio.c1_khz) != 0) return -1;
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
    if (ranging && encode_range_blank(map, mac, b) != 0) return -1;
    tails = tail_count(fields, nfields);
    if ((tails + 7) / 8 > (int)sizeof(tail_bits)) return -1;
    memset(tail_bits, 0, sizeof(tail_bits));
    bit_i = 0;
    for (ti = 0; ti < nfields; ti++) {
        if (compact_name(fields[ti].name)) continue;
        if (val_map_get(map, fields[ti].name) != NULL) tail_bits[bit_i / 8] |= (uint8_t)(1u << (bit_i % 8));
        bit_i++;
    }
    if (write_bits(b, tail_bits, tails) != 0) return -1;
    for (ti = 0; ti < nfields; ti++) {
        const Val *child;
        if (compact_name(fields[ti].name)) continue;
        child = val_map_get(map, fields[ti].name);
        if (child == NULL) continue;
        if (encode_one(&fields[ti], child, b, 0) != 0) return -1;
    }
    return 0;
}

static int encode_named(const Val *map, const char *name, const char *type, const char *unit, Buf *b) {
    Field f;
    const Val *v = map == NULL ? NULL : val_map_get(map, name);
    memset(&f, 0, sizeof(f));
    f.type = (char *)type;
    f.unit = (char *)unit;
    if (v == NULL) return write_sentinel(&f, b);
    return encode_scalar(&f, v, b);
}

static int encode_uwb_slot(const Val *map, Buf *b) {
    if (encode_named(map, "distance_m", "cmu", "m", b) != 0) return -1;
    if (encode_named(map, "accuracy_m", "cmu", "m", b) != 0) return -1;
    if (encode_named(map, "azimuth", "cdeg", "deg", b) != 0) return -1;
    if (encode_named(map, "elevation", "cdeg", "deg", b) != 0) return -1;
    if (encode_named(map, "azimuth_err", "cdegu", "deg", b) != 0) return -1;
    return encode_named(map, "elevation_err", "cdegu", "deg", b);
}

static int rest_kind(const Val *item) {
    int ok = 0;
    int kind = 0;
    const char *name;
    const Val *v = val_map_get(item, "kind");
    if (v == NULL) return 0;
    kind = (int)as_i64(v, &ok);
    if (ok) return kind;
    name = as_str(v);
    if (name == NULL) return 0;
    if (strcmp(name, "phone") == 0) return 1;
    if (strcmp(name, "module") == 0) return 2;
    if (strcmp(name, "ble") == 0) return 3;
    if (strcmp(name, "nan") == 0) return 4;
    return 0;
}

/* kind, name, then the slot for that kind. A phone or module range uses the UWB slot. */
static int encode_rest(const Val *list, Buf *b) {
    int i;
    if (list == NULL) return buf_u32(b, 0);
    if (list->tag != BAG_LIST) return -1;
    if (buf_u32(b, (uint32_t)list->nkids) != 0) return -1;
    for (i = 0; i < list->nkids; i++) {
        const Val *item = list->kids[i];
        const Val *slot;
        int kind;
        if (item == NULL || item->tag != BAG_MAP) return -1;
        kind = rest_kind(item);
        if (buf_u8(b, (unsigned)kind) != 0) return -1;
        if (encode_named(item, "name", "text", "text", b) != 0) return -1;
        slot = val_map_get(item, "uwb");
        if (slot == NULL) slot = item;
        if (kind == 1 || kind == 2) {
            if (encode_uwb_slot(slot, b) != 0) return -1;
        } else if (kind == 4) {
            if (encode_named(item, "distance_m", "cmu", "m", b) != 0) return -1;
            if (encode_named(item, "rssi", "rssi", "dbm", b) != 0) return -1;
        } else if (kind == 3) {
            if (encode_named(item, "rssi", "rssi", "dbm", b) != 0) return -1;
            if (encode_named(item, "adv", "text", "text", b) != 0) return -1;
            if (encode_named(item, "t", "dt", "ms", b) != 0) return -1;
        }
    }
    return 0;
}

static int encode_fields(const Field *fields, int nfields, const Val *map, Buf *b, int fixed) {
    uint8_t bits[128];
    int i;
    if (fixed) {
        if (map != NULL && map->tag != BAG_MAP) return -1;
        if (map != NULL && reject_unknown(fields, nfields, map) != 0) return -1;
        for (i = 0; i < nfields; i++) {
            const Val *child = map == NULL ? NULL : val_map_get(map, fields[i].name);
            if (strcmp(fields[i].name, "rest") == 0 && strcmp(fields[i].type, "list") == 0) {
                if (encode_rest(child, b) != 0) return -1;
                continue;
            }
            if (encode_one(&fields[i], child, b, 1) != 0) {
                fprintf(stderr, "ENCODE FAIL fixed %s type %s\n", fields[i].name, fields[i].type);
                return -1;
            }
        }
        return 0;
    }
    if (map->tag != BAG_MAP) return -1;
    if (reject_unknown(fields, nfields, map) != 0) return -1;
    if ((nfields + 7) / 8 > (int)sizeof(bits)) return -1;
    memset(bits, 0, sizeof(bits));
    for (i = 0; i < nfields; i++) {
        if (val_map_get(map, fields[i].name) != NULL) bits[i / 8] |= (uint8_t)(1u << (i % 8));
    }
    if (write_bits(b, bits, nfields) != 0) return -1;
    for (i = 0; i < nfields; i++) {
        const Val *child = val_map_get(map, fields[i].name);
        if (child == NULL) continue;
        if (strcmp(fields[i].name, "bssids") == 0 && strcmp(fields[i].type, "list") == 0 &&
            prefix_matches(fields[i].kids, fields[i].nkids)) {
            int k;
            int ranging = val_truth(val_map_get(map, "ranging"));
            if (child->tag != BAG_LIST) return -1;
            if (buf_u32(b, (uint32_t)child->nkids) != 0) return -1;
            for (k = 0; k < child->nkids; k++) {
                if (encode_bssid(fields[i].kids, fields[i].nkids, child->kids[k], b, ranging) != 0) return -1;
            }
            continue;
        }
        if (strcmp(fields[i].name, "rest") == 0 && strcmp(fields[i].type, "list") == 0) {
            if (encode_rest(child, b) != 0) return -1;
            continue;
        }
        if (encode_one(&fields[i], child, b, 0) != 0) {
            fprintf(stderr, "ENCODE FAIL omit %s type %s\n", fields[i].name, fields[i].type);
            return -1;
        }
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

static int read_i32(const uint8_t *p, int n, int *io, int32_t *out) {
    int ok = 1;
    uint32_t v = take_u32(p, n, io, &ok);
    if (!ok) return -1;
    *out = (int32_t)v;
    return 0;
}

static int read_i16(const uint8_t *p, int n, int *io, int16_t *out) {
    if (*io > n || 2 > n - *io) return -1;
    *out = (int16_t)(p[*io] | (p[*io + 1] << 8));
    *io += 2;
    return 0;
}

static Val *str_owned(char *s) {
    Val *v;
    if (s == NULL) return NULL;
    v = val_new(BAG_STR);
    if (v == NULL) {
        free(s);
        return NULL;
    }
    v->s = s;
    return v;
}

static char *hex_raw(const uint8_t *p, int n) {
    char *s = (char *)malloc((size_t)n * 2 + 1);
    int i;
    if (s == NULL) return NULL;
    for (i = 0; i < n; i++) sprintf(s + i * 2, "%02x", p[i]);
    s[n * 2] = 0;
    return s;
}

static int all_ff(const uint8_t *p, int n) {
    int i;
    for (i = 0; i < n; i++) if (p[i] != 0xff) return 0;
    return 1;
}

/* 0 stored, 1 unknown sentinel when drop is set, -1 error. */
static int decode_scalar(const Field *field, const uint8_t *p, int n, int *io, Val **out, int drop) {
    const char *t = field->type;
    int32_t i32 = 0;
    int16_t i16 = 0;
    int64_t i64v = 0;
    *out = NULL;
    if (named_type(t, "text") || named_type(t, "blob")) {
        int ok = 1;
        uint32_t len = take_u32(p, n, io, &ok);
        uint8_t *raw = NULL;
        if (!ok) return -1;
        if (len == 0xffffffffu) return drop ? 1 : -1;
        if (take_bytes(p, n, io, (int)len, &raw) != 0) return -1;
        if (named_type(t, "blob")) {
            char *hex = hex_encode(raw, (int)len);
            free(raw);
            *out = str_owned(hex);
        } else {
            char *text = (char *)malloc((size_t)len + 1);
            if (text == NULL) {
                free(raw);
                return -1;
            }
            memcpy(text, raw, len);
            text[len] = 0;
            free(raw);
            *out = str_owned(text);
        }
        return *out == NULL ? -1 : 0;
    }
    if (named_type(t, "ssid32")) {
        int len;
        char *text;
        if (*io > n || 33 > n - *io) return -1;
        len = p[*io];
        if (len == 255) {
            *io += 33;
            return drop ? 1 : -1;
        }
        if (len > 32) return -1;
        text = (char *)malloc((size_t)len + 1);
        if (text == NULL) return -1;
        if (len > 0) memcpy(text, p + *io + 1, (size_t)len);
        text[len] = 0;
        *io += 33;
        *out = str_owned(text);
        return *out == NULL ? -1 : 0;
    }
    if (named_type(t, "mac") || named_type(t, "b8") || named_type(t, "b2")) {
        int nb = named_type(t, "b8") ? 8 : (named_type(t, "b2") ? 2 : 6);
        if (*io > n || nb > n - *io) return -1;
        if (drop && all_ff(p + *io, nb)) {
            *io += nb;
            return 1;
        }
        if (nb == 6) *out = str_owned(mac_text(p + *io));
        else *out = str_owned(hex_raw(p + *io, nb));
        *io += nb;
        return *out == NULL ? -1 : 0;
    }
    if (named_type(t, "off") || named_type(t, "u16u")) {
        if (read_i16(p, n, io, &i16) != 0) return -1;
        if (drop && (uint16_t)i16 == 65535u) return 1;
        *out = val_i32((int)(uint16_t)i16);
        return *out == NULL ? -1 : 0;
    }
    if (named_type(t, "hz")) {
        int ok = 1;
        uint32_t v = take_u32(p, n, io, &ok);
        if (!ok) return -1;
        if (drop && v == 0) return 1;
        *out = v <= 2147483647u ? val_i32((int64_t)v) : val_i64((int64_t)v);
        return *out == NULL ? -1 : 0;
    }
    if (named_type(t, "ll") || named_type(t, "q") || named_type(t, "cm") || named_type(t, "cmu") || named_type(t, "mmu") ||
        named_type(t, "hpa") || named_type(t, "dt") || named_type(t, "sec") || named_type(t, "cms")) {
        if (read_i32(p, n, io, &i32) != 0) return -1;
        if (named_type(t, "ll")) {
            if (drop && i32 == 2147483647) return 1;
            *out = val_f64((double)i32 / 1e7);
        } else if (named_type(t, "q")) {
            if (drop && (i32 == 2147483647 || i32 > 15000000 || i32 < -15000000)) return 1;
            *out = val_f64((double)i32 / 1e7);
        } else if (named_type(t, "cm") || named_type(t, "cms")) {
            if (drop && i32 == (int32_t)0x80000000) return 1;
            *out = val_f64((double)i32 / 100.0);
        } else if (named_type(t, "cmu")) {
            if (drop && i32 < 0) return 1;
            *out = val_f64((double)i32 / 100.0);
        } else if (named_type(t, "mmu")) {
            if (drop && i32 < 0) return 1;
            *out = val_f64((double)i32 / 1000.0);
        } else if (named_type(t, "hpa")) {
            if (drop && i32 < 0) return 1;
            *out = val_f64((double)i32 / 100.0);
        } else if (named_type(t, "sec")) {
            if (drop && i32 == (int32_t)0x80000000) return 1;
            *out = val_f64((double)i32 / 1000.0);
        } else {
            if (drop && i32 == (int32_t)0x80000000) return 1;
            *out = val_i32(i32);
        }
        return *out == NULL ? -1 : 0;
    }
    if (named_type(t, "cdeg") || named_type(t, "cdegu") || named_type(t, "ut") || named_type(t, "cdb") ||
        named_type(t, "cms16") || named_type(t, "milli") || named_type(t, "centi")) {
        if (read_i16(p, n, io, &i16) != 0) return -1;
        if (named_type(t, "ut")) {
            if (drop && i16 == (int16_t)0x8000) return 1;
            *out = val_f64((double)i16);
        } else if (named_type(t, "cdeg") || named_type(t, "cdegu")) {
            if (drop && (named_type(t, "cdeg") ? i16 == (int16_t)0x8000 : i16 < 0)) return 1;
            *out = val_f64((double)i16 / 100.0);
        } else if (named_type(t, "milli")) {
            if (drop && i16 == (int16_t)0x8000) return 1;
            *out = val_f64((double)i16 / 1000.0);
        } else {
            if (drop && i16 == (int16_t)0x8000) return 1;
            *out = val_f64((double)i16 / 100.0);
        }
        return *out == NULL ? -1 : 0;
    }
    if (named_type(t, "rssi")) {
        int v;
        if (*io >= n) return -1;
        v = (int8_t)p[(*io)++];
        if (drop && v == -128) return 1;
        *out = val_i32(v);
        return *out == NULL ? -1 : 0;
    }
    if (named_type(t, "ms") || named_type(t, "ns") || named_type(t, "ps") || named_type(t, "cm64") || named_type(t, "mm64")) {
        if (take_i64(p, n, io, &i64v) != 0) return -1;
        if (named_type(t, "ms")) {
            if (drop && i64v == -1) return 1;
            *out = val_i64(i64v);
        } else if (named_type(t, "cm64")) {
            if (drop && i64v == (int64_t)((uint64_t)1 << 63)) return 1;
            *out = val_f64((double)i64v / 100.0);
        } else if (named_type(t, "mm64")) {
            if (drop && i64v == (int64_t)((uint64_t)1 << 63)) return 1;
            *out = val_f64((double)i64v / 1000.0);
        } else {
            if (drop && i64v == (int64_t)((uint64_t)1 << 63)) return 1;
            *out = val_i64(i64v);
        }
        return *out == NULL ? -1 : 0;
    }
    return -1;
}

static int put_opt(Val *map, const char *key, Val *v) {
    if (v == NULL) return 0;
    return map_put(map, key, v);
}

static int decode_uwb_slot(const uint8_t *p, int n, int *io, Val *map) {
    Field f;
    Val *v = NULL;
    int rc;
    memset(&f, 0, sizeof(f));
    f.type = (char *)"cmu";
    rc = decode_scalar(&f, p, n, io, &v, 1);
    if (rc < 0 || (rc == 0 && put_opt(map, "distance_m", v) != 0)) return -1;
    rc = decode_scalar(&f, p, n, io, &v, 1);
    if (rc < 0 || (rc == 0 && put_opt(map, "accuracy_m", v) != 0)) return -1;
    f.type = (char *)"cdeg";
    rc = decode_scalar(&f, p, n, io, &v, 1);
    if (rc < 0 || (rc == 0 && put_opt(map, "azimuth", v) != 0)) return -1;
    rc = decode_scalar(&f, p, n, io, &v, 1);
    if (rc < 0 || (rc == 0 && put_opt(map, "elevation", v) != 0)) return -1;
    f.type = (char *)"cdegu";
    rc = decode_scalar(&f, p, n, io, &v, 1);
    if (rc < 0 || (rc == 0 && put_opt(map, "azimuth_err", v) != 0)) return -1;
    rc = decode_scalar(&f, p, n, io, &v, 1);
    if (rc < 0 || (rc == 0 && put_opt(map, "elevation_err", v) != 0)) return -1;
    return 0;
}

static int decode_rest(const uint8_t *p, int n, int *io, Val **out) {
    int ok = 1;
    uint32_t count = take_u32(p, n, io, &ok);
    uint32_t i;
    Val *list;
    Field text;
    if (!ok) return -1;
    list = val_new(BAG_LIST);
    if (list == NULL) return -1;
    memset(&text, 0, sizeof(text));
    text.type = (char *)"text";
    for (i = 0; i < count; i++) {
        Val *item = val_new(BAG_MAP);
        Val *name = NULL;
        int kind;
        int rc;
        if (item == NULL || *io >= n) {
            val_free(item);
            val_free(list);
            return -1;
        }
        kind = p[(*io)++];
        if (map_put(item, "kind", val_i32(kind)) != 0) {
            val_free(item);
            val_free(list);
            return -1;
        }
        rc = decode_scalar(&text, p, n, io, &name, 1);
        if (rc < 0 || (rc == 0 && put_opt(item, "name", name) != 0)) {
            val_free(item);
            val_free(list);
            return -1;
        }
        if (kind == 1 || kind == 2) {
            Val *slot = val_new(BAG_MAP);
            if (slot == NULL || decode_uwb_slot(p, n, io, slot) != 0 || map_put(item, "uwb", slot) != 0) {
                val_free(slot);
                val_free(item);
                val_free(list);
                return -1;
            }
        } else if (kind == 4) {
            Field f;
            Val *v = NULL;
            memset(&f, 0, sizeof(f));
            f.type = (char *)"cmu";
            rc = decode_scalar(&f, p, n, io, &v, 1);
            if (rc < 0 || (rc == 0 && put_opt(item, "distance_m", v) != 0)) {
                val_free(item);
                val_free(list);
                return -1;
            }
            f.type = (char *)"rssi";
            rc = decode_scalar(&f, p, n, io, &v, 1);
            if (rc < 0 || (rc == 0 && put_opt(item, "rssi", v) != 0)) {
                val_free(item);
                val_free(list);
                return -1;
            }
        } else if (kind == 3) {
            Field f;
            Val *v = NULL;
            memset(&f, 0, sizeof(f));
            f.type = (char *)"rssi";
            rc = decode_scalar(&f, p, n, io, &v, 1);
            if (rc < 0 || (rc == 0 && put_opt(item, "rssi", v) != 0)) {
                val_free(item);
                val_free(list);
                return -1;
            }
            f.type = (char *)"text";
            rc = decode_scalar(&f, p, n, io, &v, 1);
            if (rc < 0 || (rc == 0 && put_opt(item, "adv", v) != 0)) {
                val_free(item);
                val_free(list);
                return -1;
            }
            f.type = (char *)"dt";
            rc = decode_scalar(&f, p, n, io, &v, 1);
            if (rc < 0 || (rc == 0 && put_opt(item, "t", v) != 0)) {
                val_free(item);
                val_free(list);
                return -1;
            }
        }
        if (val_add_kid(list, item) != 0) {
            val_free(item);
            val_free(list);
            return -1;
        }
    }
    *out = list;
    return 0;
}

static int decode_bssid(const Field *fields, int nfields, const uint8_t *p, int n, int *io, int ranging, Val **out);

static int decode_fields(const Field *fields, int nfields, const uint8_t *p, int n, int *io, Val **out, int fixed) {
    uint8_t *bits = NULL;
    Val *map;
    int i;
    if (fixed) {
        map = val_new(BAG_MAP);
        if (map == NULL) return -1;
        for (i = 0; i < nfields; i++) {
            Val *child = NULL;
            if (strcmp(fields[i].name, "rest") == 0 && strcmp(fields[i].type, "list") == 0) {
                if (decode_rest(p, n, io, &child) != 0) {
                    val_free(map);
                    return -1;
                }
            } else if (decode_one(&fields[i], p, n, io, &child, 1) != 0) {
                val_free(map);
                return -1;
            }
            if (child == NULL) continue;
            if (child->tag == BAG_MAP && child->nkids == 0) {
                val_free(child);
                continue;
            }
            if (map_put(map, fields[i].name, child) != 0) {
                val_free(map);
                return -1;
            }
        }
        *out = map;
        return 0;
    }
    if (read_bits(p, n, io, nfields, &bits) != 0) return -1;
    map = val_new(BAG_MAP);
    if (map == NULL) {
        free(bits);
        return -1;
    }
    for (i = 0; i < nfields; i++) {
        Val *child = NULL;
        if (!bit_on(bits, i)) continue;
        if (strcmp(fields[i].name, "bssids") == 0 && strcmp(fields[i].type, "list") == 0 &&
            prefix_matches(fields[i].kids, fields[i].nkids)) {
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
                if (decode_bssid(fields[i].kids, fields[i].nkids, p, n, io, val_truth(val_map_get(map, "ranging")), &item) != 0) {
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
        if (strcmp(fields[i].name, "rest") == 0 && strcmp(fields[i].type, "list") == 0) {
            if (decode_rest(p, n, io, &child) != 0) {
                free(bits);
                val_free(map);
                return -1;
            }
            if (child != NULL && map_put(map, fields[i].name, child) != 0) {
                free(bits);
                val_free(map);
                return -1;
            }
            continue;
        }
        if (decode_one(&fields[i], p, n, io, &child, 0) != 0) {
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

static int decode_one(const Field *field, const uint8_t *p, int n, int *io, Val **out, int fixed) {
    int i = *io;
    if (strcmp(field->type, "object") == 0) return decode_fields(field->kids, field->nkids, p, n, io, out, fixed);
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
                if (decode_fields(field->kids, field->nkids, p, n, io, &child, fixed) != 0) {
                    val_free(list);
                    return -1;
                }
            } else {
                if (field->nkids != 1 || decode_one(&field->kids[0], p, n, io, &child, fixed) != 0) {
                    val_free(list);
                    return -1;
                }
            }
            if (child == NULL) continue;
            if (val_add_kid(list, child) != 0) {
                val_free(child);
                val_free(list);
                return -1;
            }
        }
        *out = list;
        return 0;
    }
    if (sentinel_type(field->type)) {
        int rc = decode_scalar(field, p, n, io, out, fixed);
        if (rc == 1) {
            *out = NULL;
            return 0;
        }
        return rc;
    }
    if (i >= n) return -1;
    if (strcmp(field->type, "i32") == 0 && fixed) {
        int32_t v = 0;
        if (read_i32(p, n, io, &v) != 0) return -1;
        if (v == (int32_t)0x80000000) {
            *out = NULL;
            return 0;
        }
        *out = val_i32(v);
        return *out == NULL ? -1 : 0;
    }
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
        if (fixed && !finite_d((double)f)) {
            *out = NULL;
            return 0;
        }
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
        if (fixed && !finite_d(d)) {
            *out = NULL;
            return 0;
        }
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

static int put_i32(Val *map, const char *key, int v) {
    return map_put(map, key, val_i32(v));
}

static int take_u8(const uint8_t *p, int n, int *io, int *out) {
    if (*io >= n) return -1;
    *out = p[(*io)++];
    return 0;
}

static int take_u16(const uint8_t *p, int n, int *io, int *out) {
    if (*io > n || 2 > n - *io) return -1;
    *out = p[*io] | (p[*io + 1] << 8);
    *io += 2;
    return 0;
}

static int take_f64(const uint8_t *p, int n, int *io, double *out) {
    if (*io > n || 8 > n - *io) return -1;
    memcpy(out, p + *io, 8);
    *io += 8;
    return 0;
}

static int put_f64(Val *map, const char *key, double v) {
    return map_put(map, key, val_f64(v));
}

static int decode_range_blank(Val *map, const uint8_t mac[6], const uint8_t *p, int n, int *io) {
    int rtt_status, attempts, successes, mc, azf, resp, has_std, has_alt;
    int uwb_status, has_ua, has_azi, has_aza, has_el, has_ela, via_on;
    double dist, std, lat, lon, alt, ud, ua, azi, aza, el, ela;
    uint8_t via[6];
    if (take_u8(p, n, io, &rtt_status) != 0 || take_f64(p, n, io, &dist) != 0 || take_u8(p, n, io, &has_std) != 0 ||
        take_f64(p, n, io, &std) != 0 || take_u16(p, n, io, &attempts) != 0 || take_u16(p, n, io, &successes) != 0 ||
        take_u8(p, n, io, &mc) != 0 || take_u8(p, n, io, &azf) != 0 || take_u8(p, n, io, &resp) != 0 ||
        take_f64(p, n, io, &lat) != 0 || take_f64(p, n, io, &lon) != 0 || take_u8(p, n, io, &has_alt) != 0 ||
        take_f64(p, n, io, &alt) != 0) {
        return -1;
    }
    if (take_u8(p, n, io, &uwb_status) != 0 || take_f64(p, n, io, &ud) != 0 || take_u8(p, n, io, &has_ua) != 0 ||
        take_f64(p, n, io, &ua) != 0 || take_u8(p, n, io, &has_azi) != 0 || take_f64(p, n, io, &azi) != 0 ||
        take_u8(p, n, io, &has_aza) != 0 || take_f64(p, n, io, &aza) != 0 || take_u8(p, n, io, &has_el) != 0 ||
        take_f64(p, n, io, &el) != 0 || take_u8(p, n, io, &has_ela) != 0 || take_f64(p, n, io, &ela) != 0) {
        return -1;
    }
    if (take_u8(p, n, io, &via_on) != 0 || *io > n || 6 > n - *io) return -1;
    memcpy(via, p + *io, 6);
    *io += 6;
    if (rtt_status != 0) {
        Val *rtt = val_new(BAG_MAP);
        Val *status = val_str(rtt_status == 1 ? "1" : "2");
        if (rtt == NULL || status == NULL || map_put(rtt, "status", status) != 0) {
            val_free(status);
            val_free(rtt);
            return -1;
        }
        if (rtt_status == 1 && put_f64(rtt, "distance_m", dist) != 0) {
            val_free(rtt);
            return -1;
        }
        if ((has_std && put_f64(rtt, "distance_stddev_m", std) != 0) || put_i32(rtt, "attempts", attempts) != 0 ||
            put_i32(rtt, "successes", successes) != 0 || map_put(rtt, "11mc", val_bool(mc)) != 0 || map_put(rtt, "11az", val_bool(azf)) != 0) {
            val_free(rtt);
            return -1;
        }
        if (resp) {
            Val *loc = val_new(BAG_MAP);
            if (loc == NULL || put_f64(loc, "latitude", lat) != 0 || put_f64(loc, "longitude", lon) != 0 ||
                (has_alt && put_f64(loc, "altitude_m", alt) != 0) || map_put(rtt, "responder_location", loc) != 0) {
                val_free(loc);
                val_free(rtt);
                return -1;
            }
        }
        if (via_on && memcmp(via, mac, 6) != 0) {
            char *text = mac_text(via);
            Val *s = val_new(BAG_STR);
            if (text == NULL || s == NULL) {
                free(text);
                val_free(s);
                val_free(rtt);
                return -1;
            }
            s->s = text;
            if (map_put(rtt, "via_bssid", s) != 0) {
                val_free(rtt);
                return -1;
            }
        }
        if (map_put(map, "rtt", rtt) != 0) {
            val_free(rtt);
            return -1;
        }
    }
    if (uwb_status != 0) {
        Val *uwb = val_new(BAG_MAP);
        if (uwb == NULL) return -1;
        if (uwb_status == 1 && put_f64(uwb, "distance_m", ud) != 0) {
            val_free(uwb);
            return -1;
        }
        if ((has_ua && put_f64(uwb, "accuracy_m", ua) != 0) || (has_azi && put_f64(uwb, "azimuth_deg", azi) != 0) ||
            (has_aza && put_f64(uwb, "azimuth_accuracy_deg", aza) != 0) || (has_el && put_f64(uwb, "elevation_deg", el) != 0) ||
            (has_ela && put_f64(uwb, "elevation_accuracy_deg", ela) != 0)) {
            val_free(uwb);
            return -1;
        }
        if (map_put(map, "range_uwb", uwb) != 0) {
            val_free(uwb);
            return -1;
        }
    }
    return 0;
}

static int decode_bssid(const Field *fields, int nfields, const uint8_t *p, int n, int *io, int ranging, Val **out) {
    uint8_t mac[6];
    int rssi, channel, band, width, seg2 = 0;
    int escape;
    int mhz = -1;
    uint32_t freq_khz = 0, c0_khz = 0, c1_khz = 0, width_khz = 0;
    Val *map;
    char *macs;
    int ssid_len;
    int cap_len;
    Val *ies = NULL;
    int tails;
    uint8_t *bits = NULL;
    int ti;
    int bit_i;
    if (!prefix_matches(fields, nfields)) return -1;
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
        escape = (b0 & RADIO_ESCAPE_BIT) != 0;
        width = (int)b1;
    }
    if (width == 6) {
        if (*io >= n) {
            val_free(map);
            return -1;
        }
        seg2 = p[(*io)++];
    }
    if (width == 255) {
        if (*io + 4 > n) {
            val_free(map);
            return -1;
        }
        width_khz = (uint32_t)p[*io] | ((uint32_t)p[*io + 1] << 8) | ((uint32_t)p[*io + 2] << 16) | ((uint32_t)p[*io + 3] << 24);
        *io += 4;
    }
    if (escape) {
        if (*io + 12 > n) {
            val_free(map);
            return -1;
        }
        freq_khz = (uint32_t)p[*io] | ((uint32_t)p[*io + 1] << 8) | ((uint32_t)p[*io + 2] << 16) | ((uint32_t)p[*io + 3] << 24);
        c0_khz = (uint32_t)p[*io + 4] | ((uint32_t)p[*io + 5] << 8) | ((uint32_t)p[*io + 6] << 16) | ((uint32_t)p[*io + 7] << 24);
        c1_khz = (uint32_t)p[*io + 8] | ((uint32_t)p[*io + 9] << 8) | ((uint32_t)p[*io + 10] << 16) | ((uint32_t)p[*io + 11] << 24);
        *io += 12;
        if (freq_khz % 1000u == 0) mhz = (int)(freq_khz / 1000u);
    } else {
        mhz = radio_primary_mhz(band, channel);
        if (mhz < 0) {
            val_free(map);
            return -1;
        }
    }
    if (map_put(map, "rssi", val_i32(rssi)) != 0) {
        val_free(map);
        return -1;
    }
    if (mhz >= 0 && put_i32(map, "freq_mhz", mhz) != 0) {
        val_free(map);
        return -1;
    }
    if (escape && put_i32(map, "freq_khz", (int)freq_khz) != 0) {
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
        char label[32];
        if (radio_width_text(width, label, (int)sizeof(label))) {
            Val *w = val_str(label);
            if (w == NULL || map_put(map, "channel_width", w) != 0) {
                val_free(w);
                val_free(map);
                return -1;
            }
        }
        if (width == 255 && put_i32(map, "width_khz", (int)width_khz) != 0) {
            val_free(map);
            return -1;
        }
        if (!escape) {
            int dc0 = 0, dc1 = 0;
            if (radio_derived_centres(band, channel, width, seg2, &dc0, &dc1)) {
                if (dc0 > 0 && put_i32(map, "center_freq0_mhz", dc0) != 0) {
                    val_free(map);
                    return -1;
                }
                if (dc1 > 0 && put_i32(map, "center_freq1_mhz", dc1) != 0) {
                    val_free(map);
                    return -1;
                }
            }
        } else {
            if (c0_khz != 0) {
                if (put_i32(map, "centre0_khz", (int)c0_khz) != 0) {
                    val_free(map);
                    return -1;
                }
                if (c0_khz % 1000u == 0 && put_i32(map, "center_freq0_mhz", (int)(c0_khz / 1000u)) != 0) {
                    val_free(map);
                    return -1;
                }
            }
            if (c1_khz != 0) {
                if (put_i32(map, "centre1_khz", (int)c1_khz) != 0) {
                    val_free(map);
                    return -1;
                }
                if (c1_khz % 1000u == 0 && put_i32(map, "center_freq1_mhz", (int)(c1_khz / 1000u)) != 0) {
                    val_free(map);
                    return -1;
                }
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
    if (ranging && decode_range_blank(map, mac, p, n, io) != 0) {
        val_free(map);
        return -1;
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
            if (decode_one(&fields[ti], p, n, io, &child, 0) != 0) {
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
    return encode_fields(rec->fields, rec->nfields, map, payload, rec->fixed);
}

int walk_decode_record(const Rec *rec, const uint8_t *payload, int len, Val **out) {
    int i = 0;
    if (decode_fields(rec->fields, rec->nfields, payload, len, &i, out, rec->fixed) != 0) return -1;
    /* Extra bytes after the fields do not reject a valid record. */
    (void)len;
    return 0;
}

int walk_frame(int type_code, const uint8_t *payload, int payload_len, Buf *out) {
    uint8_t type[2];
    if (payload_len < 0) return -1;
    if ((uint64_t)payload_len > 0xffffffffull) return -1;
    type[0] = (uint8_t)type_code;
    type[1] = (uint8_t)(type_code >> 8);
    if (buf_u32(out, (uint32_t)payload_len) != 0) return -1;
    if (buf_bytes(out, type, 2) != 0) return -1;
    if (payload_len > 0 && buf_bytes(out, payload, payload_len) != 0) return -1;
    return 0;
}

int walk_check_frame(const uint8_t *frame, size_t len, int *type, const uint8_t **payload, int *payload_len) {
    uint32_t length;
    if (len < 6) return -1;
    length = (uint32_t)frame[0] | ((uint32_t)frame[1] << 8) | ((uint32_t)frame[2] << 16) | ((uint32_t)frame[3] << 24);
    if ((size_t)length > (size_t)INT_MAX) return -1;
    if ((size_t)length + 6u > len) return -1;
    *type = frame[4] | (frame[5] << 8);
    *payload = frame + 6;
    *payload_len = (int)length;
    return 0;
}

int walk_jni_len(size_t n) {
    if (n > (size_t)INT_MAX) return WALK_ENCODE;
    return WALK_OK;
}
