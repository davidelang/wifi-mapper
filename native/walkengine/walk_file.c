#define _FILE_OFFSET_BITS 64
#define _GNU_SOURCE

#include "walk_engine.h"

#include "walk_bag.h"
#include "walk_codec.h"
#include "walk_crc.h"
#include "walk_schema.h"

#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

static long page_size(void) {
    long p = sysconf(_SC_PAGESIZE);
    return p > 0 ? p : 4096;
}

uint64_t walk_default_reserve(void) {
    if (sizeof(void *) >= 8) return 16ull << 30;
    return 512ull << 20;
}

static void *reserve_map(uint64_t bytes) {
    void *p = mmap(NULL, (size_t)bytes, PROT_NONE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (p == MAP_FAILED) return NULL;
    return p;
}

static uint64_t choose_reserve(uint64_t requested) {
    if (requested != 0) return requested;
    if (sizeof(void *) >= 8) return walk_default_reserve();
    {
        uint64_t sizes[] = {1536ull << 20, 1024ull << 20, 768ull << 20, 512ull << 20};
        int i;
        for (i = 0; i < 4; i++) {
            void *p = reserve_map(sizes[i]);
            if (p != NULL) {
                munmap(p, (size_t)sizes[i]);
                return sizes[i];
            }
        }
    }
    return 0;
}

struct Walk {
    int fd;
    Schema *schema;
    void *base;
    uint64_t reserve;
    uint64_t mapped;
    uint64_t end;
    uint32_t generation;
    int active_slot;
    pthread_mutex_t lock;
    int unsynced;
};

struct WalkRead {
    int fd;
    void *map;
    size_t len;
    Schema *schema;
    uint64_t end;
    uint64_t cursor;
};

static uint32_t ru32(const uint8_t *p) {
    return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

static uint64_t ru64(const uint8_t *p) {
    uint64_t v = 0;
    int i;
    for (i = 0; i < 8; i++) v |= (uint64_t)p[i] << (8 * i);
    return v;
}

static void wu32(uint8_t *p, uint32_t v) {
    p[0] = (uint8_t)v;
    p[1] = (uint8_t)(v >> 8);
    p[2] = (uint8_t)(v >> 16);
    p[3] = (uint8_t)(v >> 24);
}

static void wu64(uint8_t *p, uint64_t v) {
    int i;
    for (i = 0; i < 8; i++) p[i] = (uint8_t)(v >> (8 * i));
}

static int slot_ok(const uint8_t *slot, uint64_t *end, uint32_t *gen) {
    uint64_t value = ru64(slot);
    uint32_t crc = ru32(slot + 8);
    uint32_t generation = ru32(slot + 12);
    uint8_t raw[8];
    wu64(raw, value);
    if (walk_crc32(raw, 8) != crc) return 0;
    *end = value;
    *gen = generation;
    return 1;
}

static void write_slot(uint8_t *slot, uint64_t end, uint32_t gen) {
    uint8_t raw[8];
    wu64(raw, end);
    memcpy(slot, raw, 8);
    wu32(slot + 8, walk_crc32(raw, 8));
    __sync_synchronize();
    wu32(slot + 12, gen);
}

static int find_header_end(const uint8_t *p, int n) {
    const char *mark = "END-HEADER\n";
    int mlen = 11;
    int i;
    if (n < mlen) return -1;
    for (i = 0; i + mlen <= n; i++) {
        if (memcmp(p + i, mark, (size_t)mlen) == 0) return i + mlen;
    }
    return -1;
}

static int ensure_mapped(Walk *w, uint64_t need) {
    long page = page_size();
    uint64_t want;
    if (need > w->reserve) return WALK_FULL;
    if (need <= w->mapped) return WALK_OK;
    want = w->mapped == 0 ? (uint64_t)page : w->mapped;
    while (want < need) {
        if (want > w->reserve / 2) {
            want = w->reserve;
            break;
        }
        want *= 2;
    }
    if (want > w->reserve) want = w->reserve;
    want = (want + (uint64_t)page - 1) & ~((uint64_t)page - 1);
    if (want > w->reserve) return WALK_FULL;
    if (ftruncate(w->fd, (off_t)want) != 0) return WALK_IO;
    if (w->mapped == 0) {
        void *m = mmap(w->base, (size_t)want, PROT_READ | PROT_WRITE, MAP_FIXED | MAP_SHARED, w->fd, 0);
        if (m == MAP_FAILED) return WALK_IO;
    } else {
        void *m = mmap((uint8_t *)w->base + w->mapped, (size_t)(want - w->mapped), PROT_READ | PROT_WRITE,
            MAP_FIXED | MAP_SHARED, w->fd, (off_t)w->mapped);
        if (m == MAP_FAILED) return WALK_IO;
    }
    w->mapped = want;
    return WALK_OK;
}

static int publish(Walk *w, uint64_t end) {
    int slot = w->active_slot == 0 ? 1 : 0;
    uint8_t *base = (uint8_t *)w->base;
    uint32_t gen = w->generation + 1;
    if (gen == 0) gen = 1;
    write_slot(base + w->schema->text_len + (uint64_t)slot * 16ull, end, gen);
    w->active_slot = slot;
    w->generation = gen;
    w->end = end;
    w->unsynced++;
    return WALK_OK;
}

static uint64_t records_begin(const Schema *schema) {
    return (uint64_t)schema->text_len + 32ull;
}

static int walk_records_until(const Schema *schema, const uint8_t *base, uint64_t limit, uint64_t *good_end, Buf *bags) {
    uint64_t cursor = records_begin(schema);
    int count = 0;
    Buf local;
    int own = bags == NULL;
    if (own) buf_init(&local);
    else local = *bags;
    if (put_count_records(&local, 0) != 0) return WALK_ENCODE;
    while (cursor + 10 <= limit) {
        int type = 0;
        const uint8_t *payload = NULL;
        int payload_len = 0;
        uint32_t length = ru32(base + cursor);
        uint64_t frame = 10ull + (uint64_t)length;
        const Rec *rec;
        Val *val = NULL;
        Buf bag;
        if (frame < 10 || cursor + frame > limit) break;
        if (walk_check_frame(base + cursor, (int)frame, &type, &payload, &payload_len) != 0) break;
        rec = schema_code(schema, type);
        if (rec == NULL) {
            cursor += frame;
            continue;
        }
        if (walk_decode_record(rec, payload, payload_len, &val) != 0) break;
        buf_init(&bag);
        if (val_to_bag(val, &bag) != 0) {
            val_free(val);
            buf_free(&bag);
            break;
        }
        val_free(val);
        if (put_named_bag(&local, rec->name, bag.p, bag.n) != 0) {
            buf_free(&bag);
            if (own) buf_free(&local);
            return WALK_ENCODE;
        }
        buf_free(&bag);
        cursor += frame;
        count++;
    }
    wu32(local.p, (uint32_t)count);
    if (good_end != NULL) *good_end = cursor;
    if (own) buf_free(&local);
    else *bags = local;
    return WALK_OK;
}

static int recover(Walk *w) {
    uint8_t *base = (uint8_t *)w->base;
    uint64_t slot_at = (uint64_t)w->schema->text_len;
    uint64_t end0 = 0, end1 = 0;
    uint32_t gen0 = 0, gen1 = 0;
    int ok0, ok1;
    uint64_t published;
    uint32_t gen;
    int slot;
    uint64_t good = records_begin(w->schema);
    struct stat st;
    if (fstat(w->fd, &st) != 0) return WALK_IO;
    ok0 = slot_ok(base + slot_at, &end0, &gen0);
    ok1 = slot_ok(base + slot_at + 16, &end1, &gen1);
    if (!ok0 && !ok1) return WALK_IO;
    if (ok0 && (!ok1 || gen0 >= gen1)) {
        published = end0;
        gen = gen0;
        slot = 0;
    } else {
        published = end1;
        gen = gen1;
        slot = 1;
    }
    if (published > (uint64_t)st.st_size) published = (uint64_t)st.st_size;
    if (published < records_begin(w->schema)) published = records_begin(w->schema);
    if (walk_records_until(w->schema, base, published, &good, NULL) != WALK_OK) return WALK_IO;
    w->end = good;
    w->generation = gen;
    w->active_slot = slot;
    if (good != published) {
        if (ftruncate(w->fd, (off_t)((good + (uint64_t)page_size() - 1) & ~((uint64_t)page_size() - 1))) != 0) return WALK_IO;
        publish(w, good);
    }
    return WALK_OK;
}

int walk_open(Walk **out, const char *path, const char *header, uint64_t reserve) {
    Walk *w;
    int fd;
    struct stat st;
    uint64_t bytes;
    void *base;
    size_t header_len;
    if (header == NULL || out == NULL) return WALK_ENCODE;
    header_len = strlen(header);
    if (header_len < 12 || memcmp(header, "WMAP ", 5) != 0) return WALK_ENCODE;
    if (strstr(header, "END-HEADER\n") == NULL) return WALK_ENCODE;
    bytes = choose_reserve(reserve);
    if (bytes < header_len + 32) return WALK_IO;
    base = reserve_map(bytes);
    if (base == NULL) return WALK_IO;
    fd = open(path, O_RDWR | O_CREAT, 0660);
    if (fd < 0) {
        munmap(base, (size_t)bytes);
        return WALK_IO;
    }
    w = (Walk *)calloc(1, sizeof(Walk));
    if (w == NULL) {
        close(fd);
        munmap(base, (size_t)bytes);
        return WALK_IO;
    }
    pthread_mutex_init(&w->lock, NULL);
    w->fd = fd;
    w->base = base;
    w->reserve = bytes;
    if (fstat(fd, &st) != 0) {
        walk_close(w);
        return WALK_IO;
    }
    if (st.st_size == 0) {
        Schema *schema = NULL;
        int rc;
        if (schema_parse(header, (int)header_len, &schema) != 0) {
            walk_close(w);
            return WALK_ENCODE;
        }
        w->schema = schema;
        rc = ensure_mapped(w, (uint64_t)schema->text_len + 32ull);
        if (rc != WALK_OK) {
            walk_close(w);
            return rc;
        }
        memcpy(w->base, schema->text, schema->text_len);
        w->end = records_begin(schema);
        w->generation = 0;
        w->active_slot = 1;
        publish(w, w->end);
        w->unsynced = 0;
        *out = w;
        return WALK_OK;
    }
    {
        uint8_t *prefix = NULL;
        int take = st.st_size > 1024 * 1024 ? 1024 * 1024 : (int)st.st_size;
        int hend;
        prefix = (uint8_t *)malloc((size_t)take);
        if (prefix == NULL || pread(fd, prefix, (size_t)take, 0) != take) {
            free(prefix);
            walk_close(w);
            return WALK_IO;
        }
        hend = find_header_end(prefix, take);
        if (hend < 0 || schema_parse((char *)prefix, hend, &w->schema) != 0) {
            free(prefix);
            walk_close(w);
            return WALK_ENCODE;
        }
        free(prefix);
        if (ensure_mapped(w, (uint64_t)st.st_size > records_begin(w->schema) ? (uint64_t)st.st_size : records_begin(w->schema)) != WALK_OK) {
            walk_close(w);
            return WALK_IO;
        }
        if (recover(w) != WALK_OK) {
            walk_close(w);
            return WALK_IO;
        }
        *out = w;
        return WALK_OK;
    }
}

int walk_append_bag(Walk *w, const char *type, const uint8_t *bag, int bag_len) {
    const Rec *rec;
    Val *val = NULL;
    Buf payload;
    Buf frame;
    int rc;
    if (w == NULL || type == NULL || bag == NULL || bag_len < 0) return WALK_ENCODE;
    pthread_mutex_lock(&w->lock);
    rec = schema_find(w->schema, type);
    if (rec == NULL) {
        pthread_mutex_unlock(&w->lock);
        return WALK_ENCODE;
    }
    if (bag_parse(bag, bag_len, &val, NULL) != 0 || val->tag != BAG_MAP) {
        val_free(val);
        pthread_mutex_unlock(&w->lock);
        return WALK_ENCODE;
    }
    buf_init(&payload);
    buf_init(&frame);
    if (walk_encode_record(rec, val, &payload) != 0 || walk_frame(rec->code, payload.p, payload.n, &frame) != 0) {
        val_free(val);
        buf_free(&payload);
        buf_free(&frame);
        pthread_mutex_unlock(&w->lock);
        return WALK_ENCODE;
    }
    val_free(val);
    buf_free(&payload);
    if (w->end > w->reserve || (uint64_t)frame.n > w->reserve - w->end) {
        buf_free(&frame);
        pthread_mutex_unlock(&w->lock);
        return WALK_FULL;
    }
    rc = ensure_mapped(w, w->end + (uint64_t)frame.n);
    if (rc != WALK_OK) {
        buf_free(&frame);
        pthread_mutex_unlock(&w->lock);
        return rc;
    }
    memcpy((uint8_t *)w->base + w->end, frame.p, (size_t)frame.n);
    __sync_synchronize();
    publish(w, w->end + (uint64_t)frame.n);
    buf_free(&frame);
    pthread_mutex_unlock(&w->lock);
    return WALK_OK;
}

int walk_records(Walk *w, uint8_t **out, int *out_len) {
    Buf bags;
    uint64_t good = 0;
    if (w == NULL) return WALK_IO;
    buf_init(&bags);
    pthread_mutex_lock(&w->lock);
    if (walk_records_until(w->schema, (uint8_t *)w->base, w->end, &good, &bags) != WALK_OK) {
        buf_free(&bags);
        pthread_mutex_unlock(&w->lock);
        return WALK_ENCODE;
    }
    pthread_mutex_unlock(&w->lock);
    *out = bags.p;
    *out_len = bags.n;
    return WALK_OK;
}

int walk_pending(Walk *w) {
    int n;
    if (w == NULL) return 0;
    pthread_mutex_lock(&w->lock);
    n = w->unsynced;
    pthread_mutex_unlock(&w->lock);
    return n;
}

int walk_sync(Walk *w, int do_fsync) {
    int fd;
    void *base;
    uint64_t mapped;
    if (w == NULL) return WALK_IO;
    pthread_mutex_lock(&w->lock);
    fd = w->fd;
    base = w->base;
    mapped = w->mapped;
    w->unsynced = 0;
    pthread_mutex_unlock(&w->lock);
    if (!do_fsync) return WALK_OK;
    if (mapped > 0 && msync(base, (size_t)mapped, MS_SYNC) != 0) return WALK_IO;
    if (fsync(fd) != 0) return WALK_IO;
    return WALK_OK;
}

void walk_close(Walk *w) {
    if (w == NULL) return;
    if (w->base != NULL && w->reserve != 0) munmap(w->base, (size_t)w->reserve);
    if (w->fd >= 0) close(w->fd);
    schema_free(w->schema);
    pthread_mutex_destroy(&w->lock);
    free(w);
}

static int read_published(const uint8_t *base, size_t len, Schema *schema, uint64_t *end) {
    uint64_t slot_at;
    uint64_t end0 = 0, end1 = 0;
    uint32_t gen0 = 0, gen1 = 0;
    int ok0, ok1;
    int hend = find_header_end(base, (int)(len > 1024 * 1024 ? 1024 * 1024 : len));
    if (hend < 0) return -1;
    slot_at = (uint64_t)hend;
    if (slot_at + 32 > len) return -1;
    ok0 = slot_ok(base + slot_at, &end0, &gen0);
    ok1 = slot_ok(base + slot_at + 16, &end1, &gen1);
    if (!ok0 && !ok1) return -1;
    if (ok0 && (!ok1 || gen0 >= gen1)) *end = end0;
    else *end = end1;
    if (*end > len) *end = len;
    (void)schema;
    return hend;
}

int walk_read_open(WalkRead **out, const char *path) {
    int fd;
    struct stat st;
    void *map;
    int hend;
    WalkRead *r;
    fd = open(path, O_RDONLY);
    if (fd < 0) return WALK_IO;
    if (fstat(fd, &st) != 0 || st.st_size <= 0) {
        close(fd);
        return WALK_IO;
    }
    map = mmap(NULL, (size_t)st.st_size, PROT_READ, MAP_PRIVATE, fd, 0);
    if (map == MAP_FAILED) {
        close(fd);
        return WALK_IO;
    }
    r = (WalkRead *)calloc(1, sizeof(WalkRead));
    if (r == NULL) {
        munmap(map, (size_t)st.st_size);
        close(fd);
        return WALK_IO;
    }
    r->fd = fd;
    r->map = map;
    r->len = (size_t)st.st_size;
    hend = read_published((uint8_t *)map, r->len, NULL, &r->end);
    if (hend < 0 || schema_parse((char *)map, hend, &r->schema) != 0) {
        walk_read_close(r);
        return WALK_ENCODE;
    }
    r->cursor = records_begin(r->schema);
    *out = r;
    return WALK_OK;
}

int walk_read_bags(WalkRead *r, uint8_t **out, int *out_len) {
    Buf bags;
    uint64_t good = 0;
    if (r == NULL) return WALK_IO;
    buf_init(&bags);
    if (walk_records_until(r->schema, (uint8_t *)r->map, r->end, &good, &bags) != WALK_OK) {
        buf_free(&bags);
        return WALK_ENCODE;
    }
    *out = bags.p;
    *out_len = bags.n;
    return WALK_OK;
}

void walk_read_close(WalkRead *r) {
    if (r == NULL) return;
    if (r->map != NULL) munmap(r->map, r->len);
    if (r->fd >= 0) close(r->fd);
    schema_free(r->schema);
    free(r);
}

int walk_parse(const uint8_t *bytes, int len, uint8_t **out, int *out_len) {
    int hend;
    Schema *schema = NULL;
    uint64_t end = 0;
    Buf bags;
    uint64_t good = 0;
    if (bytes == NULL || len < 0) return WALK_ENCODE;
    hend = read_published(bytes, (size_t)len, NULL, &end);
    if (hend < 0 || schema_parse((char *)bytes, hend, &schema) != 0) return WALK_ENCODE;
    buf_init(&bags);
    if (walk_records_until(schema, bytes, end, &good, &bags) != WALK_OK) {
        buf_free(&bags);
        schema_free(schema);
        return WALK_ENCODE;
    }
    schema_free(schema);
    *out = bags.p;
    *out_len = bags.n;
    return WALK_OK;
}

static int json_escape(Buf *b, const char *s) {
    const unsigned char *p;
    if (buf_u8(b, '"') != 0) return -1;
    for (p = (const unsigned char *)s; *p; p++) {
        char tmp[8];
        if (*p == '"' || *p == '\\') {
            if (buf_u8(b, '\\') != 0 || buf_u8(b, *p) != 0) return -1;
        } else if (*p < 0x20) {
            snprintf(tmp, sizeof(tmp), "\\u%04x", *p);
            if (buf_bytes(b, tmp, 6) != 0) return -1;
        } else if (buf_u8(b, *p) != 0) {
            return -1;
        }
    }
    return buf_u8(b, '"');
}

static int val_json(const Val *v, Buf *b);

static int val_json(const Val *v, Buf *b) {
    int i;
    char num[64];
    if (v == NULL) return buf_bytes(b, "null", 4);
    if (v->tag == BAG_BOOL) return buf_bytes(b, v->i ? "true" : "false", v->i ? 4 : 5);
    if (v->tag == BAG_I32 || v->tag == BAG_I64) {
        snprintf(num, sizeof(num), "%lld", (long long)v->i);
        return buf_bytes(b, num, (int)strlen(num));
    }
    if (v->tag == BAG_F64) {
        snprintf(num, sizeof(num), "%.17g", v->d);
        return buf_bytes(b, num, (int)strlen(num));
    }
    if (v->tag == BAG_STR) return json_escape(b, v->s == NULL ? "" : v->s);
    if (v->tag == BAG_LIST) {
        if (buf_u8(b, '[') != 0) return -1;
        for (i = 0; i < v->nkids; i++) {
            if (i > 0 && buf_u8(b, ',') != 0) return -1;
            if (val_json(v->kids[i], b) != 0) return -1;
        }
        return buf_u8(b, ']');
    }
    if (v->tag == BAG_MAP) {
        int first = 1;
        if (buf_u8(b, '{') != 0) return -1;
        for (i = 0; i + 1 < v->nkids; i += 2) {
            if (v->kids[i]->tag != BAG_STR) return -1;
            if (!first && buf_u8(b, ',') != 0) return -1;
            first = 0;
            if (json_escape(b, v->kids[i]->s) != 0) return -1;
            if (buf_u8(b, ':') != 0) return -1;
            if (val_json(v->kids[i + 1], b) != 0) return -1;
        }
        return buf_u8(b, '}');
    }
    return -1;
}

int walk_jsonl_scans(const uint8_t *file, int file_len, char **out, int *out_len) {
    int hend;
    Schema *schema = NULL;
    uint64_t end = 0;
    uint64_t cursor;
    Buf text;
    if (read_published(file, (size_t)file_len, NULL, &end) < 0) return WALK_ENCODE;
    hend = find_header_end(file, file_len);
    if (hend < 0 || schema_parse((char *)file, hend, &schema) != 0) return WALK_ENCODE;
    buf_init(&text);
    cursor = records_begin(schema);
    while (cursor + 10 <= end) {
        int type = 0;
        const uint8_t *payload = NULL;
        int payload_len = 0;
        uint32_t length = ru32(file + cursor);
        uint64_t frame = 10ull + length;
        const Rec *rec;
        Val *val = NULL;
        if (frame < 10 || cursor + frame > end) break;
        if (walk_check_frame(file + cursor, (int)frame, &type, &payload, &payload_len) != 0) break;
        rec = schema_code(schema, type);
        if (rec == NULL) {
            cursor += frame;
            continue;
        }
        if (strcmp(rec->name, "scan") == 0 && walk_decode_record(rec, payload, payload_len, &val) == 0) {
            if (text.n > 0 && buf_u8(&text, '\n') != 0) {
                val_free(val);
                buf_free(&text);
                schema_free(schema);
                return WALK_ENCODE;
            }
            if (val_json(val, &text) != 0) {
                val_free(val);
                buf_free(&text);
                schema_free(schema);
                return WALK_ENCODE;
            }
            val_free(val);
        }
        cursor += frame;
    }
    if (buf_u8(&text, 0) != 0) {
        buf_free(&text);
        schema_free(schema);
        return WALK_ENCODE;
    }
    schema_free(schema);
    *out = (char *)text.p;
    *out_len = text.n - 1;
    return WALK_OK;
}
