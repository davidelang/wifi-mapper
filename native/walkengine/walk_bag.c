#include "walk_bag.h"

#include <stdlib.h>
#include <string.h>

void buf_init(Buf *b) {
    b->p = NULL;
    b->n = 0;
    b->cap = 0;
}

void buf_reset(Buf *b) {
    if (b != NULL) b->n = 0;
}

void buf_free(Buf *b) {
    free(b->p);
    b->p = NULL;
    b->n = 0;
    b->cap = 0;
}

int buf_reserve(Buf *b, int more) {
    int need;
    uint8_t *next;
    if (more < 0) return -1;
    need = b->n + more;
    if (need < b->n) return -1;
    if (need <= b->cap) return 0;
    if (b->cap > (1 << 30) / 2) return -1;
    {
        int cap = b->cap == 0 ? 64 : b->cap;
        while (cap < need) {
            if (cap > (1 << 30)) return -1;
            cap *= 2;
        }
        next = (uint8_t *)realloc(b->p, (size_t)cap);
        if (next == NULL) return -1;
        b->p = next;
        b->cap = cap;
    }
    return 0;
}

int buf_u8(Buf *b, unsigned v) {
    if (buf_reserve(b, 1) != 0) return -1;
    b->p[b->n++] = (uint8_t)v;
    return 0;
}

int buf_bytes(Buf *b, const void *p, int n) {
    if (n < 0) return -1;
    if (n == 0) return 0;
    if (buf_reserve(b, n) != 0) return -1;
    memcpy(b->p + b->n, p, (size_t)n);
    b->n += n;
    return 0;
}

int buf_u16(Buf *b, unsigned v) {
    uint8_t d[2];
    d[0] = (uint8_t)v;
    d[1] = (uint8_t)(v >> 8);
    return buf_bytes(b, d, 2);
}

int buf_u32(Buf *b, uint32_t v) {
    uint8_t d[4];
    d[0] = (uint8_t)v;
    d[1] = (uint8_t)(v >> 8);
    d[2] = (uint8_t)(v >> 16);
    d[3] = (uint8_t)(v >> 24);
    return buf_bytes(b, d, 4);
}

int buf_u64(Buf *b, uint64_t v) {
    uint8_t d[8];
    int i;
    for (i = 0; i < 8; i++) d[i] = (uint8_t)(v >> (8 * i));
    return buf_bytes(b, d, 8);
}

int buf_i64(Buf *b, int64_t v) {
    return buf_u64(b, (uint64_t)v);
}

int buf_f64(Buf *b, double v) {
    uint64_t bits = 0;
    memcpy(&bits, &v, 8);
    return buf_u64(b, bits);
}

Val *val_new(int tag) {
    Val *v = (Val *)calloc(1, sizeof(Val));
    if (v != NULL) v->tag = tag;
    return v;
}

void val_free(Val *v) {
    int i;
    if (v == NULL) return;
    free(v->s);
    for (i = 0; i < v->nkids; i++) val_free(v->kids[i]);
    free(v->kids);
    free(v);
}

static int val_add(Val *parent, Val *child) {
    Val **next;
    if (child == NULL) return -1;
    next = (Val **)realloc(parent->kids, (size_t)(parent->nkids + 1) * sizeof(Val *));
    if (next == NULL) return -1;
    parent->kids = next;
    parent->kids[parent->nkids++] = child;
    return 0;
}

int val_put(Val *map, const char *key, Val *value) {
    Val *k;
    size_t n;
    if (map == NULL || map->tag != BAG_MAP || key == NULL || value == NULL) return -1;
    k = val_new(BAG_STR);
    if (k == NULL) return -1;
    n = strlen(key);
    k->s = (char *)malloc(n + 1);
    if (k->s == NULL) {
        val_free(k);
        return -1;
    }
    memcpy(k->s, key, n + 1);
    k->i = (int64_t)n;
    if (val_add(map, k) != 0) {
        val_free(k);
        return -1;
    }
    if (val_add(map, value) != 0) return -1;
    return 0;
}

Val *val_map_get(const Val *map, const char *key) {
    int i;
    if (map == NULL || map->tag != BAG_MAP) return NULL;
    for (i = 0; i + 1 < map->nkids; i += 2) {
        Val *k = map->kids[i];
        if (k->tag == BAG_STR && k->s != NULL && strcmp(k->s, key) == 0) return map->kids[i + 1];
    }
    return NULL;
}

int val_truth(const Val *v) {
    if (v == NULL) return 0;
    if (v->tag == BAG_BOOL) return v->i != 0;
    if (v->tag == BAG_I32 || v->tag == BAG_I64) return v->i != 0;
    return 1;
}

static int need(const uint8_t *p, int n, int i, int k) {
    if (k < 0 || i < 0 || i > n || k > n - i) return -1;
    (void)p;
    return 0;
}

static uint32_t ru32(const uint8_t *p) {
    return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

static uint16_t ru16(const uint8_t *p) {
    return (uint16_t)(p[0] | (p[1] << 8));
}

static int64_t ri64(const uint8_t *p) {
    uint64_t v = 0;
    int i;
    for (i = 0; i < 8; i++) v |= (uint64_t)p[i] << (8 * i);
    return (int64_t)v;
}

static int parse_at(const uint8_t *p, int n, int *io, Val **out) {
    int i = *io;
    int tag;
    Val *v;
    if (need(p, n, i, 1) != 0) return -1;
    tag = p[i++];
    v = val_new(tag);
    if (v == NULL) return -1;
    if (tag == BAG_I32) {
        if (need(p, n, i, 4) != 0) goto fail;
        v->i = (int32_t)ru32(p + i);
        i += 4;
    } else if (tag == BAG_I64) {
        if (need(p, n, i, 8) != 0) goto fail;
        v->i = ri64(p + i);
        i += 8;
    } else if (tag == BAG_F64) {
        uint64_t bits;
        if (need(p, n, i, 8) != 0) goto fail;
        bits = (uint64_t)ri64(p + i);
        memcpy(&v->d, &bits, 8);
        i += 8;
    } else if (tag == BAG_BOOL) {
        if (need(p, n, i, 1) != 0) goto fail;
        v->i = p[i++] ? 1 : 0;
    } else if (tag == BAG_STR) {
        uint32_t len;
        if (need(p, n, i, 4) != 0) goto fail;
        len = ru32(p + i);
        i += 4;
        if (need(p, n, i, (int)len) != 0) goto fail;
        v->s = (char *)malloc((size_t)len + 1);
        if (v->s == NULL) goto fail;
        memcpy(v->s, p + i, len);
        v->s[len] = 0;
        v->i = (int64_t)len;
        i += (int)len;
    } else if (tag == BAG_MAP || tag == BAG_LIST) {
        uint32_t count;
        uint32_t k;
        if (need(p, n, i, 4) != 0) goto fail;
        count = ru32(p + i);
        i += 4;
        if (count > 1000000u) goto fail;
        for (k = 0; k < count; k++) {
            if (tag == BAG_MAP) {
                uint16_t keylen;
                Val *key;
                Val *child = NULL;
                if (need(p, n, i, 2) != 0) goto fail;
                keylen = ru16(p + i);
                i += 2;
                if (need(p, n, i, keylen) != 0) goto fail;
                key = val_new(BAG_STR);
                if (key == NULL) goto fail;
                key->s = (char *)malloc((size_t)keylen + 1);
                if (key->s == NULL) {
                    val_free(key);
                    goto fail;
                }
                memcpy(key->s, p + i, keylen);
                key->s[keylen] = 0;
                key->i = keylen;
                i += keylen;
                if (val_add(v, key) != 0) {
                    val_free(key);
                    goto fail;
                }
                if (parse_at(p, n, &i, &child) != 0) goto fail;
                if (val_add(v, child) != 0) {
                    val_free(child);
                    goto fail;
                }
            } else {
                Val *child = NULL;
                if (parse_at(p, n, &i, &child) != 0) goto fail;
                if (val_add(v, child) != 0) {
                    val_free(child);
                    goto fail;
                }
            }
        }
    } else {
        goto fail;
    }
    *io = i;
    *out = v;
    return 0;
fail:
    val_free(v);
    return -1;
}

int bag_parse(const uint8_t *p, int n, Val **out, int *used) {
    int i = 0;
    if (parse_at(p, n, &i, out) != 0) return -1;
    if (used != NULL) *used = i;
    return 0;
}

int val_to_bag(const Val *v, Buf *b) {
    int start = b->n;
    int i;
    if (v == NULL) return -1;
    if (buf_u8(b, (unsigned)v->tag) != 0) return -1;
    if (v->tag == BAG_I32) return buf_u32(b, (uint32_t)(int32_t)v->i);
    if (v->tag == BAG_I64) return buf_i64(b, v->i);
    if (v->tag == BAG_F64) return buf_f64(b, v->d);
    if (v->tag == BAG_BOOL) return buf_u8(b, v->i ? 1u : 0u);
    if (v->tag == BAG_STR) {
        int len = v->s == NULL ? 0 : (int)strlen(v->s);
        if (buf_u32(b, (uint32_t)len) != 0) return -1;
        return buf_bytes(b, v->s, len);
    }
    if (v->tag == BAG_LIST) {
        if (buf_u32(b, (uint32_t)v->nkids) != 0) return -1;
        for (i = 0; i < v->nkids; i++) {
            if (val_to_bag(v->kids[i], b) != 0) return -1;
        }
        return 0;
    }
    if (v->tag == BAG_MAP) {
        int pairs = v->nkids / 2;
        if (v->nkids != pairs * 2) return -1;
        if (buf_u32(b, (uint32_t)pairs) != 0) return -1;
        for (i = 0; i < pairs; i++) {
            Val *key = v->kids[i * 2];
            int len;
            if (key->tag != BAG_STR || key->s == NULL) return -1;
            len = (int)strlen(key->s);
            if (len > 65535) return -1;
            if (buf_u16(b, (unsigned)len) != 0) return -1;
            if (buf_bytes(b, key->s, len) != 0) return -1;
            if (val_to_bag(v->kids[i * 2 + 1], b) != 0) return -1;
        }
        return 0;
    }
    b->n = start;
    return -1;
}

int put_count_records(Buf *b, int count) {
    return buf_u32(b, (uint32_t)count);
}

int put_named_bag(Buf *b, const char *name, const uint8_t *bag, int bag_len) {
    int len = (int)strlen(name);
    if (len > 65535 || bag_len < 0) return -1;
    if (buf_u16(b, (unsigned)len) != 0) return -1;
    if (buf_bytes(b, name, len) != 0) return -1;
    if (buf_u32(b, (uint32_t)bag_len) != 0) return -1;
    return buf_bytes(b, bag, bag_len);
}
