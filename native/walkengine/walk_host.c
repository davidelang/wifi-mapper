#define _GNU_SOURCE

#include "walk_engine.h"
#include "wm_clock.h"

#include "walk_bag.h"
#include "walk_codec.h"
#include "walk_crc.h"

#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

static int failures;

static void expect(int cond, const char *msg) {
    if (!cond) {
        fprintf(stderr, "FAIL %s\n", msg);
        failures++;
    }
}

static const char HEADER[] =
    "WALK 2\n"
    "byte_order little-endian\n"
    "endian little\n"
    "length_counts payload_bytes\n"
    "frame u32le length, u16le type, payload[length], u32le crc32\n"
    "checksum crc32 of the type u16 and the payload; the length is not covered\n"
    "end_offset dual_slot u64le end, u32le crc32 of those 8 bytes, u32le generation; two slots; the higher valid generation wins\n"
    "end_slots begin immediately after the header text\n"
    "presence bitmap little-endian; bit 0 of byte 0 is field 0\n"
    "compact u8 u16 u32 u64 i8 i16 i32 i64 f32 f64\n"
    "bytes u32le count then octets\n"
    "list u32le count then items\n"
    "unknown_record skip by frame length when the checksum matches\n"
    "reserved_slot kind u16 link u32 cap u32; two banks; each bank u32le len, octets[cap], u32le crc32, u32le score, u32le generation; generation 0 is empty; the higher score with a valid crc is the best payload; a torn bank leaves the other\n"
    "bssid 6 octets\n"
    "ssid u8 length then octets; 255 means omitted\n"
    "rssi i8 dBm\n"
    "channel u8\n"
    "band 2 bits: 0=2.4 1=5 2=6; bit 2 marks a frequency escape\n"
    "width u8 code: 0=unknown 1=20 2=40+ 3=40- 4=80 5=160 6=80+80 7=320-1 8=320-2 9=5 10=10 11-15=1,2,4,8,16 16-21=60 GHz widths 22-254=reserved 255=u32le width_khz; code 6 then seg2 u8\n"
    "escape three u32le kHz values freq, centre0, centre1; 0 means none; 5935 is 6 GHz channel 2; 5960 and 60 GHz escape\n"
    "capabilities u16 length then octets; 65535 means omitted; stored in full\n"
    "ies u32 count then id u16, body length u16, body octets; 4294967295 means omitted; stored in full\n"
    "rtt on the bssid is inside the range blank when ranging is set\n"
    "range_blank 111 bytes on each bssid when the scan ranging flag is set; status 0 is blank, 1 stores a distance including zero, 2 was attempted with no distance; presence bytes keep a missing distance standard deviation and a missing responder altitude absent\n"
    "rest variable list after the bssids\n"
    "segment_block type 31, fixed entries, updated in place\n"
    "bssid_tail presence bitmap of the bssid fields that are not in the compact prefix\n"
    "record scan 5 v u8 count seq i32 count utc_ms bytes i64 mono_us bytes i64 ranging u8 bool "
    "bssids list object (bssid bytes text rssi i8 dbm freq_mhz u16 mhz ssid bytes text channel_width bytes text "
    "center_freq0_mhz i32 mhz center_freq1_mhz i32 mhz "
    "freq_khz u32 khz centre0_khz u32 khz centre1_khz u32 khz width_khz u32 khz "
    "capabilities bytes text "
    "rtt object (status bytes text distance_m f64 m attempts i32 count successes i32 count) "
    "range_uwb object (distance_m f64 m) "
    "ies list object (id i32 count hex bytes hex) "
    "heard_us bytes i64) "
    "uwb list object (address bytes text distance_m f64 m bssid bytes text)\n"
    "record note 6 seq i32 count\n"
    "END-HEADER\n";

static Val *i32(int v) {
    Val *n = val_new(BAG_I32);
    n->i = v;
    return n;
}

static Val *i64(long long v) {
    Val *n = val_new(BAG_I64);
    n->i = v;
    return n;
}

static Val *f64(double v) {
    Val *n = val_new(BAG_F64);
    n->d = v;
    return n;
}

static Val *strv(const char *s) {
    Val *n = val_new(BAG_STR);
    n->s = strdup(s);
    n->i = (int64_t)strlen(s);
    return n;
}

static Val *bssid(const char *mac, int rssi, int mhz, const char *ssid) {
    Val *m = val_new(BAG_MAP);
    val_put(m, "bssid", strv(mac));
    val_put(m, "rssi", i32(rssi));
    val_put(m, "freq_mhz", i32(mhz));
    if (ssid != NULL) val_put(m, "ssid", strv(ssid));
    val_put(m, "heard_us", i64(10));
    return m;
}

static Val *scan_map(void) {
    Val *map = val_new(BAG_MAP);
    Val *list = val_new(BAG_LIST);
    Val *ies = val_new(BAG_LIST);
    Val *ie = val_new(BAG_MAP);
    Val *rtt = val_new(BAG_MAP);
    Val *uwb = val_new(BAG_LIST);
    Val *sight = val_new(BAG_MAP);
    Val *normal;
    Val *escape;
    val_put(ie, "id", i32(0));
    val_put(ie, "hex", strv("001122"));
    ies->kids = (Val **)realloc(ies->kids, sizeof(Val *));
    ies->kids[0] = ie;
    ies->nkids = 1;
    normal = bssid("aa:bb:cc:dd:ee:01", -40, 2412, "lobby");
    val_put(normal, "channel_width", strv("40"));
    val_put(normal, "capabilities", strv("[ESS]"));
    val_put(normal, "ies", ies);
    val_put(rtt, "status", strv("success"));
    val_put(rtt, "distance_m", f64(1.5));
    val_put(rtt, "attempts", i32(2));
    val_put(rtt, "successes", i32(1));
    val_put(normal, "rtt", rtt);
    escape = bssid("aa:bb:cc:dd:ee:02", -55, 5935, NULL);
    {
        Val *channel2 = bssid("aa:bb:cc:dd:ee:04", -30, 5960, NULL);
        list->kids = (Val **)calloc(3, sizeof(Val *));
        list->kids[0] = normal;
        list->kids[1] = escape;
        list->kids[2] = channel2;
        list->nkids = 3;
    }
    val_put(sight, "address", strv("uwb-peer"));
    val_put(sight, "distance_m", f64(3.25));
    uwb->kids = (Val **)calloc(1, sizeof(Val *));
    uwb->kids[0] = sight;
    uwb->nkids = 1;
    val_put(map, "v", i32(1));
    val_put(map, "ranging", i32(1));
    val_put(map, "seq", i32(1));
    val_put(map, "utc_ms", i64(1000));
    val_put(map, "mono_us", i64(2000));
    val_put(map, "bssids", list);
    val_put(map, "uwb", uwb);
    return map;
}

static int append_val(Walk *w, const char *type, Val *map) {
    Buf bag;
    int rc;
    buf_init(&bag);
    if (val_to_bag(map, &bag) != 0) return WALK_ENCODE;
    rc = walk_append_bag(w, type, bag.p, bag.n);
    buf_free(&bag);
    val_free(map);
    return rc;
}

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

static int find_bytes(const uint8_t *p, int n, const uint8_t *pat, int pn) {
    int i;
    if (p == NULL || pat == NULL || pn <= 0 || n < pn) return 0;
    for (i = 0; i + pn <= n; i++) {
        if (memcmp(p + i, pat, (size_t)pn) == 0) return 1;
    }
    return 0;
}

static int find_i32(const uint8_t *p, int n, int v) {
    int i;
    uint8_t b0 = (uint8_t)v;
    if (p == NULL || n < 5) return 0;
    for (i = 0; i + 5 <= n; i++) {
        if (p[i] == BAG_I32 && p[i + 1] == b0 && p[i + 2] == 0 && p[i + 3] == 0 && p[i + 4] == 0) return 1;
    }
    return 0;
}

static int slot_end(const uint8_t *slot, uint64_t *end, uint32_t *gen) {
    uint64_t value = ru64(slot);
    uint32_t crc = ru32(slot + 8);
    uint8_t raw[8];
    int i;
    for (i = 0; i < 8; i++) raw[i] = (uint8_t)(value >> (8 * i));
    if (walk_crc32(raw, 8) != crc) return 0;
    *end = value;
    *gen = ru32(slot + 12);
    return 1;
}

static void expect_known_decode_failure_keeps_the_tail(const char *dir) {
    char path[512];
    Walk *w = NULL;
    uint8_t *file = NULL;
    long file_n = 0;
    FILE *fp;
    int hend = 0;
    uint64_t end = 0, end0 = 0, end1 = 0;
    uint32_t gen0 = 0, gen1 = 0;
    int ok0, ok1;
    uint64_t cursor;
    uint64_t frames[3];
    int nframes = 0;
    uint8_t *bags = NULL;
    int bags_n = 0;
    snprintf(path, sizeof(path), "%s/keep.wm", dir);
    remove(path);
    expect(walk_open(&w, path, HEADER, 1 << 20) == WALK_OK, "open keep");
    {
        Val *a = val_new(BAG_MAP);
        Val *b = val_new(BAG_MAP);
        Val *c = val_new(BAG_MAP);
        val_put(a, "seq", i32(1));
        val_put(b, "seq", i32(2));
        val_put(c, "seq", i32(3));
        expect(append_val(w, "note", a) == WALK_OK, "note 1");
        expect(append_val(w, "note", b) == WALK_OK, "note 2");
        expect(append_val(w, "note", c) == WALK_OK, "note 3");
    }
    expect(walk_sync(w, 1) == WALK_OK, "sync keep");
    walk_close(w);
    fp = fopen(path, "r+b");
    expect(fp != NULL, "open keep file");
    if (fp == NULL) return;
    fseek(fp, 0, SEEK_END);
    file_n = ftell(fp);
    fseek(fp, 0, SEEK_SET);
    file = (uint8_t *)malloc((size_t)file_n);
    if (file == NULL || fread(file, 1, (size_t)file_n, fp) != (size_t)file_n) {
        expect(0, "slurp keep");
        fclose(fp);
        free(file);
        return;
    }
    while (hend + 11 <= file_n && memcmp(file + hend, "END-HEADER\n", 11) != 0) hend++;
    hend += 11;
    ok0 = slot_end(file + hend, &end0, &gen0);
    ok1 = slot_end(file + hend + 16, &end1, &gen1);
    if (ok0 && (!ok1 || gen0 >= gen1)) end = end0;
    else end = end1;
    cursor = (uint64_t)hend + 32;
    while (cursor + 10 <= end && nframes < 3) {
        uint32_t length = ru32(file + cursor);
        frames[nframes++] = cursor;
        cursor += 10ull + length;
    }
    expect(nframes == 3, "three notes");
    if (nframes == 3) {
        uint32_t len = ru32(file + frames[1]);
        uint32_t crc;
        file[frames[1] + 4] = 5;
        /* Bit 5 is the bssid list. A count with no item stays a checksum-valid decode failure. */
        file[frames[1] + 6] = 0x20;
        if (len >= 5) {
            file[frames[1] + 7] = 1;
            file[frames[1] + 8] = 0;
            file[frames[1] + 9] = 0;
            file[frames[1] + 10] = 0;
        }
        crc = walk_crc32_2(file + frames[1] + 4, 2, file + frames[1] + 6, (int)len);
        wu32(file + frames[1] + 6 + len, crc);
        fseek(fp, 0, SEEK_SET);
        expect(fwrite(file, 1, (size_t)file_n, fp) == (size_t)file_n, "rewrite keep");
    }
    fclose(fp);
    w = NULL;
    expect(walk_open(&w, path, HEADER, 1 << 20) == WALK_OK, "reopen keep");
    if (w != NULL) walk_close(w);
    fp = fopen(path, "rb");
    if (fp != NULL) {
        fseek(fp, 0, SEEK_END);
        file_n = ftell(fp);
        fseek(fp, 0, SEEK_SET);
        free(file);
        file = (uint8_t *)malloc((size_t)file_n);
        if (file == NULL || fread(file, 1, (size_t)file_n, fp) != (size_t)file_n) file_n = 0;
        fclose(fp);
    }
    walk_decode_failures_reset();
    expect(file != NULL && walk_parse(file, (int)file_n, &bags, &bags_n) == WALK_OK, "parse keep");
    expect(bags != NULL && ru32(bags) == 2, "checksum-valid decode failure is counted and the tail stays");
    expect(walk_decode_failures() >= 1, "decode failure counted");
    expect(bags != NULL && find_i32(bags, bags_n, 1) && find_i32(bags, bags_n, 3), "notes around the record stay");
    free(bags);
    free(file);
    remove(path);
}

static int count_lines(const char *s) {
    int n = 0;
    if (s == NULL || s[0] == 0) return 0;
    n = 1;
    for (; *s; s++) if (*s == '\n') n++;
    return n;
}

static void expect_dump_stops_and_resyncs(const char *dir) {
    char path[512];
    Walk *w = NULL;
    uint8_t *file = NULL;
    uint8_t *bad = NULL;
    long file_n = 0;
    FILE *fp;
    int hend = 0;
    uint64_t end = 0, end0 = 0, end1 = 0;
    uint32_t gen0 = 0, gen1 = 0;
    int ok0, ok1;
    uint64_t cursor;
    uint64_t frames[3];
    int nframes = 0;
    char *dump = NULL;
    int dump_n = 0;
    snprintf(path, sizeof(path), "%s/dump.wm", dir);
    remove(path);
    expect(walk_open(&w, path, HEADER, 1 << 20) == WALK_OK, "dump open");
    {
        Val *a = val_new(BAG_MAP);
        Val *b = val_new(BAG_MAP);
        Val *c = val_new(BAG_MAP);
        val_put(a, "seq", i32(11));
        val_put(b, "seq", i32(22));
        val_put(c, "seq", i32(33));
        expect(append_val(w, "note", a) == WALK_OK, "dump note 1");
        expect(append_val(w, "note", b) == WALK_OK, "dump note 2");
        expect(append_val(w, "note", c) == WALK_OK, "dump note 3");
    }
    walk_close(w);
    fp = fopen(path, "rb");
    expect(fp != NULL, "dump file");
    if (fp == NULL) return;
    fseek(fp, 0, SEEK_END);
    file_n = ftell(fp);
    fseek(fp, 0, SEEK_SET);
    file = (uint8_t *)malloc((size_t)file_n);
    if (file == NULL || fread(file, 1, (size_t)file_n, fp) != (size_t)file_n) {
        expect(0, "dump slurp");
        fclose(fp);
        free(file);
        return;
    }
    fclose(fp);
    while (hend + 11 <= file_n && memcmp(file + hend, "END-HEADER\n", 11) != 0) hend++;
    hend += 11;
    ok0 = slot_end(file + hend, &end0, &gen0);
    ok1 = slot_end(file + hend + 16, &end1, &gen1);
    if (ok0 && (!ok1 || gen0 >= gen1)) end = end0;
    else end = end1;
    cursor = (uint64_t)hend + 32;
    while (cursor + 10 <= end && nframes < 3) {
        uint32_t length = ru32(file + cursor);
        frames[nframes++] = cursor;
        cursor += 10ull + length;
    }
    expect(nframes == 3, "dump three notes");
    if (nframes == 3) {
        size_t full = (size_t)frames[2] + 10u + ru32(file + frames[2]);
        size_t cut = full > 4 ? full - 4 : full;
        expect(cut > (size_t)frames[2] + 10 && cut < (size_t)file_n, "partial cut is inside the last record");
        expect(walk_dump(file, cut, 0, &dump, &dump_n) == WALK_OK, "partial last record stops");
        expect(dump != NULL && strstr(dump, "\"seq\":11") != NULL, "partial keeps the first note");
        expect(dump != NULL && strstr(dump, "\"seq\":33") == NULL, "partial last record is not decoded");
        expect(count_lines(dump) == 2, "partial stops after complete records");
        free(dump);
        dump = NULL;
        expect(walk_dump(file, cut, 1, &dump, &dump_n) == WALK_OK, "partial resync");
        expect(dump != NULL && strstr(dump, "skipped_from") != NULL, "partial resync reports the tail");
        expect(dump != NULL && strstr(dump, "\"seq\":33") == NULL, "partial resync does not invent the tail");
        free(dump);
        dump = NULL;
        bad = (uint8_t *)malloc((size_t)file_n);
        expect(bad != NULL, "bad copy");
        if (bad != NULL) {
            memcpy(bad, file, (size_t)file_n);
            bad[frames[1] + 8] ^= 0xff;
            expect(walk_dump(bad, (size_t)file_n, 0, &dump, &dump_n) == WALK_OK, "bad record stops");
            expect(dump != NULL && strstr(dump, "\"seq\":11") != NULL, "bad record keeps the earlier note");
            expect(dump == NULL || strstr(dump, "\"seq\":33") == NULL, "bad record hides later notes");
            expect(dump == NULL || strstr(dump, "skipped_from") == NULL, "default does not resync");
            free(dump);
            dump = NULL;
            expect(walk_dump(bad, (size_t)file_n, 1, &dump, &dump_n) == WALK_OK, "resync continues");
            expect(dump != NULL && strstr(dump, "skipped_from") != NULL, "resync reports the skip");
            expect(dump != NULL && strstr(dump, "\"seq\":11") != NULL, "resync keeps the earlier note");
            expect(dump != NULL && strstr(dump, "\"seq\":33") != NULL, "resync keeps the later note");
            free(dump);
            free(bad);
        }
    }
    free(file);
    remove(path);
}

static void expect_prefix_mismatch_fails(const char *dir) {
    char path[512];
    Walk *w = NULL;
    static const char bad[] =
        "WMAP 2\n"
        "byte_order little-endian\n"
        "endian little\n"
        "length_counts payload_bytes\n"
        "frame u32le length, u16le type, payload[length], u32le crc32\n"
        "checksum crc32 of the type u16 and the payload; the length is not covered\n"
        "end_offset dual_slot u64le end, u32le crc32 of those 8 bytes, u32le generation; two slots; the higher valid generation wins\n"
        "end_slots begin immediately after the header text\n"
        "presence bitmap little-endian; bit 0 of byte 0 is field 0\n"
        "compact u8 u16 u32 u64 i8 i16 i32 i64 f32 f64\n"
        "bytes u32le count then octets\n"
        "list u32le count then items\n"
        "unknown_record skip by frame length when the checksum matches\n"
        "bssid 6 octets\n"
        "ssid u8 length then octets; 255 means omitted\n"
        "rssi i8 dBm\n"
        "channel u8\n"
        "band 2 bits: 0=2.4 1=5 2=6; bit 2 marks a frequency escape\n"
        "width u8 code\n"
        "escape three u32le kHz values\n"
        "capabilities u16 length then octets; 65535 means omitted\n"
        "ies u32 count\n"
        "rtt on the bssid: u8 present, then the rtt object\n"
        "bssid_tail presence bitmap of the bssid fields that are not in the compact prefix\n"
        "record scan 5 v u8 count seq i32 count utc_ms bytes i64 mono_us bytes i64 "
        "bssids list object (bssid bytes text rssi i8 dbm freq_mhz u16 mhz ssid bytes text channel_width bytes text "
        "center_freq0_mhz i32 mhz center_freq1_mhz i32 mhz "
        "freq_khz u32 khz centre0_khz u32 khz centre1_khz u32 khz width_khz u32 khz "
        "capabilities bytes text "
        "ies list object (id i32 count hex bytes hex) "
        "rtt object (status bytes text distance_m f64 m attempts i32 count successes i32 count) "
        "heard_us bytes i64) "
        "uwb list object (address bytes text distance_m f64 m bssid bytes text)\n"
        "END-HEADER\n";
    snprintf(path, sizeof(path), "%s/prefix.wm", dir);
    remove(path);
    expect(walk_open(&w, path, bad, 1 << 20) == WALK_ENCODE, "WMAP 2 is rejected");
    if (w != NULL) walk_close(w);
    remove(path);
}

static int bag_of(Val *map, Buf *bag) {
    buf_init(bag);
    if (val_to_bag(map, bag) != 0) {
        val_free(map);
        return -1;
    }
    val_free(map);
    return 0;
}

static int bags_contain(Walk *w, const char *text) {
    uint8_t *bags = NULL;
    int n = 0;
    int ok;
    if (walk_records(w, &bags, &n) != WALK_OK) return 0;
    ok = bags != NULL && n > 0 && memmem(bags, (size_t)n, text, strlen(text)) != NULL;
    free(bags);
    return ok;
}

static void corrupt_idle_bank(uint8_t *file, long n) {
    long i;
    for (i = 0; i + 10 < n; i++) {
        uint32_t length = ru32(file + i);
        int type = file[i + 4] | (file[i + 5] << 8);
        uint32_t cap;
        uint8_t *body;
        uint32_t g0;
        uint32_t g1;
        if (type != 30 || i + 10 + (long)length > n) continue;
        if (length < 10) continue;
        cap = ru32(file + i + 12);
        if (10u + 2u * (cap + 16u) != length) continue;
        body = file + i + 6;
        g0 = ru32(body + 10u + 12u + cap);
        g1 = ru32(body + 10u + (cap + 16u) + 12u + cap);
        if (g0 == 0 && g1 == 0) continue;
        if (g1 > g0) body[10u + 4u] ^= 0xff;
        else body[10u + (cap + 16u) + 4u] ^= 0xff;
        return;
    }
}

static void expect_slots(const char *dir) {
    char path[512];
    char *wmap = NULL;
    Walk *w = NULL;
    Buf bag;
    uint8_t *file = NULL;
    long file_n = 0;
    FILE *fp;
    Val *note;
    snprintf(path, sizeof(path), "%s/slot.wm", dir);
    remove(path);
    expect(walk_open(&w, path, HEADER, 1 << 20) == WALK_OK, "slot open");
    note = val_new(BAG_MAP);
    val_put(note, "seq", i32(1));
    val_put(note, "bssids", val_new(BAG_LIST));
    {
        Val *list = val_map_get(note, "bssids");
        list->kids = (Val **)calloc(1, sizeof(Val *));
        list->kids[0] = bssid("aa:bb:cc:dd:ee:11", -20, 2412, "before-slot");
        list->nkids = 1;
    }
    expect(append_val(w, "scan", note) == WALK_OK, "scan before slot");
    expect(walk_reserve_slot(w, 1, 5, 64) == WALK_OK, "reserve scan slot");
    note = val_new(BAG_MAP);
    val_put(note, "seq", i32(9));
    val_put(note, "bssids", val_new(BAG_LIST));
    {
        Val *list = val_map_get(note, "bssids");
        list->kids = (Val **)calloc(1, sizeof(Val *));
        list->kids[0] = bssid("aa:bb:cc:dd:ee:22", -20, 2412, "after-slot");
        list->nkids = 1;
    }
    expect(append_val(w, "scan", note) == WALK_OK, "scan after slot");
    expect(!bags_contain(w, "best-a"), "empty slot has no payload");
    expect(bags_contain(w, "before-slot"), "record before the slot loads");
    expect(bags_contain(w, "after-slot"), "record after the empty slot loads");
    note = val_new(BAG_MAP);
    val_put(note, "seq", i32(5));
    val_put(note, "device", strv("best-a"));
    expect(bag_of(note, &bag) == 0, "bag a");
    expect(walk_fill_slot(w, 1, 5, bag.p, bag.n, 2) == WALK_OK, "fill a");
    buf_free(&bag);
    expect(bags_contain(w, "best-a"), "fill a is stored");
    note = val_new(BAG_MAP);
    val_put(note, "seq", i32(5));
    val_put(note, "device", strv("worse"));
    expect(bag_of(note, &bag) == 0, "bag worse");
    expect(walk_fill_slot(w, 1, 5, bag.p, bag.n, 1) == WALK_OK, "worse score is ignored");
    buf_free(&bag);
    expect(!bags_contain(w, "worse"), "worse payload is not the best");
    expect(bags_contain(w, "best-a"), "best a stays");
    note = val_new(BAG_MAP);
    val_put(note, "seq", i32(5));
    val_put(note, "device", strv("best-b"));
    expect(bag_of(note, &bag) == 0, "bag b");
    expect(walk_fill_slot(w, 1, 5, bag.p, bag.n, 3) == WALK_OK, "fill b");
    buf_free(&bag);
    expect(bags_contain(w, "best-b"), "better payload replaces");
    walk_close(w);
    w = NULL;
    fp = fopen(path, "r+b");
    expect(fp != NULL, "reopen slot file");
    if (fp != NULL) {
        fseek(fp, 0, SEEK_END);
        file_n = ftell(fp);
        fseek(fp, 0, SEEK_SET);
        file = (uint8_t *)malloc((size_t)file_n);
        expect(file != NULL && fread(file, 1, (size_t)file_n, fp) == (size_t)file_n, "read slot file");
        corrupt_idle_bank(file, file_n);
        fseek(fp, 0, SEEK_SET);
        expect(fwrite(file, 1, (size_t)file_n, fp) == (size_t)file_n, "write torn bank");
        fclose(fp);
        free(file);
    }
    expect(walk_open(&w, path, HEADER, 1 << 20) == WALK_OK, "open after torn bank");
    expect(bags_contain(w, "best-b"), "torn bank leaves the best payload");
    expect(bags_contain(w, "before-slot"), "torn fill keeps the earlier record");
    expect(bags_contain(w, "after-slot"), "torn fill keeps the later record");
    if (w != NULL) walk_close(w);
    remove(path);

    wmap = (char *)malloc(sizeof(HEADER));
    expect(wmap != NULL, "wmap header");
    if (wmap != NULL) {
        memcpy(wmap, HEADER, sizeof(HEADER));
        memcpy(wmap, "WMAP 2\n", 7);
        snprintf(path, sizeof(path), "%s/wmap2.wm", dir);
        remove(path);
        w = NULL;
        expect(walk_open(&w, path, wmap, 1 << 20) == WALK_ENCODE, "WMAP 2 is rejected");
        note = val_new(BAG_MAP);
        val_put(note, "seq", i32(4));
        val_free(note);
        if (w != NULL) walk_close(w);
        remove(path);
        free(wmap);
    }
}

int main(int argc, char **argv) {
    const char *dir = argc > 1 ? argv[1] : ".";
    char path[512];
    Walk *w = NULL;
    WalkRead *r = NULL;
    uint8_t *bags = NULL;
    int bags_n = 0;
    char *jsonl = NULL;
    int jsonl_n = 0;
    uint8_t *file = NULL;
    long file_n = 0;
    FILE *fp;
    StopFix fixes[20];
    StopMean mean;
    double pos[4];
    double got[4];
    Refilter *filt = NULL;
    int generation = 0;
    int done = 0;
    snprintf(path, sizeof(path), "%s/round.wm", dir);
    remove(path);
    expect(sizeof(void *) < 8 || walk_default_reserve() == (16ull << 30), "64-bit reserve is 16 GiB");
    expect(walk_open(&w, path, HEADER, 1 << 20) == WALK_OK, "open");
    expect(append_val(w, "scan", scan_map()) == WALK_OK, "append scan");
    {
        Val *note = val_new(BAG_MAP);
        val_put(note, "seq", i32(2));
        expect(append_val(w, "note", note) == WALK_OK, "append note");
    }
    expect(walk_sync(w, 1) == WALK_OK, "sync");
    walk_close(w);
    w = NULL;
    fp = fopen(path, "rb");
    expect(fp != NULL, "read file");
    if (fp != NULL) {
        fseek(fp, 0, SEEK_END);
        file_n = ftell(fp);
        fseek(fp, 0, SEEK_SET);
        file = (uint8_t *)malloc((size_t)file_n);
        expect(fread(file, 1, (size_t)file_n, fp) == (size_t)file_n, "slurp");
        fclose(fp);
    }
    expect(file != NULL && memcmp(file, "WALK 2\n", 7) == 0, "magic");
    expect(file == NULL || memcmp(file, "WMAP 3", 6) != 0, "magic is not WMAP 3");
    expect(walk_jsonl_scans(file, (int)file_n, &jsonl, &jsonl_n) == WALK_OK, "jsonl");
    expect(jsonl != NULL && strstr(jsonl, "uwb-peer") != NULL, "jsonl uwb");
    expect(jsonl != NULL && strstr(jsonl, "\"bssid\"") != NULL, "jsonl has a bssid on the radio");
    expect(jsonl != NULL && strstr(jsonl, "5935") != NULL, "5935 is 6 GHz channel 2");
    expect(jsonl != NULL && strstr(jsonl, "5960000") != NULL, "5960 escapes as exact kHz and is not channel 2");
    {
        const uint8_t lobby[] = {
            0xaa, 0xbb, 0xcc, 0xdd, 0xee, 0x01, 5, 'l', 'o', 'b', 'b', 'y', 0xd8, 1, 0x00, 0x02,
        };
        const uint8_t channel2[] = {
            0xaa, 0xbb, 0xcc, 0xdd, 0xee, 0x02, 255, 0xc9, 2, 0x02, 0x00,
        };
        const uint8_t escape[] = {
            0xaa, 0xbb, 0xcc, 0xdd, 0xee, 0x04, 255, 0xe2, 0x00, 0x06, 0x00,
            0x40, 0xf1, 0x5a, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
        };
        expect(file != NULL && find_bytes(file, (int)file_n, lobby, (int)sizeof(lobby)), "ssid precedes rssi and the band is two bits");
        expect(file != NULL && find_bytes(file, (int)file_n, channel2, (int)sizeof(channel2)), "5935 is channel 2 without a frequency escape");
        expect(file != NULL && find_bytes(file, (int)file_n, escape, (int)sizeof(escape)), "5960 escapes with u32 kHz");
        expect(jsonl != NULL && strstr(jsonl, "\"40\"") != NULL, "width is the next byte after the band bits");
    }
    expect(jsonl != NULL && strstr(jsonl, "uwb-peer") != NULL && strstr(strstr(jsonl, "uwb"), "bssid") == NULL, "uwb entry has no bssid");
    expect(walk_parse(file, (int)file_n, &bags, &bags_n) == WALK_OK, "parse");
    expect(bags_n > 4 && ru32(bags) == 2, "two records");
    /* Tear the tail: flip the last payload byte inside the published end. */
    {
        int hend = 0;
        while (hend + 11 <= file_n && memcmp(file + hend, "END-HEADER\n", 11) != 0) hend++;
        hend += 11;
        {
            uint64_t end = ru64(file + hend);
            uint32_t length;
            uint64_t cursor = (uint64_t)hend + 32;
            uint64_t second = 0;
            while (cursor + 10 <= end) {
                length = ru32(file + cursor);
                if (second == 0 && cursor != (uint64_t)hend + 32) second = cursor;
                if (cursor == (uint64_t)hend + 32) second = 0;
                cursor += 10ull + length;
            }
            /* second record starts after the first frame */
            cursor = (uint64_t)hend + 32;
            length = ru32(file + cursor);
            second = cursor + 10ull + length;
            if (second + 10 < (uint64_t)file_n) file[second + 8] ^= 0xff;
        }
        fp = fopen(path, "wb");
        fwrite(file, 1, (size_t)file_n, fp);
        fclose(fp);
    }
    expect(walk_open(&w, path, HEADER, 1 << 20) == WALK_OK, "reopen torn");
    {
        uint8_t *kept = NULL;
        int kept_n = 0;
        expect(walk_records(w, &kept, &kept_n) == WALK_OK, "records after tear");
        expect(kept != NULL && ru32(kept) == 1, "torn tail drops only the bad record");
        free(kept);
    }
    walk_close(w);
    /* Unknown type is skipped, not a torn tail. */
    snprintf(path, sizeof(path), "%s/unknown.wm", dir);
    remove(path);
    expect(walk_open(&w, path, HEADER, 1 << 20) == WALK_OK, "open splice");
    {
        Val *note = val_new(BAG_MAP);
        val_put(note, "seq", i32(7));
        expect(append_val(w, "note", note) == WALK_OK, "note");
    }
    walk_close(w);
    fp = fopen(path, "rb");
    fseek(fp, 0, SEEK_END);
    file_n = ftell(fp);
    fseek(fp, 0, SEEK_SET);
    free(file);
    file = (uint8_t *)malloc((size_t)file_n + 64);
    fread(file, 1, (size_t)file_n, fp);
    fclose(fp);
    {
        int hend = 0;
        uint8_t unknown[16];
        uint32_t crc;
        uint8_t type_payload[4];
        uint64_t end = 0;
        uint32_t gen = 0;
        int slot = 0;
        int s;
        while (memcmp(file + hend, "END-HEADER\n", 11) != 0) hend++;
        hend += 11;
        for (s = 0; s < 2; s++) {
            uint8_t raw[8];
            uint64_t value = ru64(file + hend + s * 16);
            uint32_t got = ru32(file + hend + s * 16 + 8);
            uint32_t generation = ru32(file + hend + s * 16 + 12);
            int i;
            for (i = 0; i < 8; i++) raw[i] = (uint8_t)(value >> (8 * i));
            if (walk_crc32(raw, 8) == got && generation >= gen) {
                gen = generation;
                end = value;
                slot = s;
            }
        }
        type_payload[0] = 99;
        type_payload[1] = 0;
        type_payload[2] = 0xab;
        type_payload[3] = 0xcd;
        crc = walk_crc32(type_payload, 4);
        wu32(unknown, 2);
        unknown[4] = 99;
        unknown[5] = 0;
        unknown[6] = 0xab;
        unknown[7] = 0xcd;
        wu32(unknown + 8, crc);
        memmove(file + end + 12, file + end, (size_t)(file_n - (long)end));
        memcpy(file + end, unknown, 12);
        file_n += 12;
        end += 12;
        wu64(file + hend + slot * 16, end);
        wu32(file + hend + slot * 16 + 8, walk_crc32(file + hend + slot * 16, 8));
        wu32(file + hend + slot * 16 + 12, gen);
        fp = fopen(path, "wb");
        fwrite(file, 1, (size_t)file_n, fp);
        fclose(fp);
    }
    expect(walk_open(&w, path, HEADER, 1 << 20) == WALK_OK, "open with unknown");
    {
        uint8_t *kept = NULL;
        int kept_n = 0;
        expect(walk_records(w, &kept, &kept_n) == WALK_OK, "skip unknown");
        expect(kept != NULL && ru32(kept) == 1, "known record kept");
        free(kept);
    }
    walk_close(w);
    /* Filling the reservation is a distinct status. */
    snprintf(path, sizeof(path), "%s/full.wm", dir);
    remove(path);
    expect(walk_open(&w, path, HEADER, 8192) == WALK_OK, "small reserve");
    {
        Val *map = val_new(BAG_MAP);
        Val *list = val_new(BAG_LIST);
        Val *one = bssid("aa:bb:cc:dd:ee:03", -20, 2412, NULL);
        char *big = (char *)malloc(7000);
        memset(big, 'A', 6999);
        big[6999] = 0;
        val_put(one, "capabilities", strv(big));
        free(big);
        list->kids = (Val **)calloc(1, sizeof(Val *));
        list->kids[0] = one;
        list->nkids = 1;
        val_put(map, "seq", i32(1));
        val_put(map, "bssids", list);
        expect(append_val(w, "scan", map) == WALK_FULL, "full status");
    }
    walk_close(w);
    memset(fixes, 0, sizeof(fixes));
    fixes[0].east = 0;
    fixes[0].north = 0;
    fixes[0].sigma = 1;
    fixes[0].has_sigma = 1;
    fixes[0].time_ms = 0;
    fixes[1].east = 2;
    fixes[1].north = 0;
    fixes[1].sigma = 1;
    fixes[1].has_sigma = 1;
    fixes[1].time_ms = 1000;
    fixes[2].east = 2;
    fixes[2].north = 0;
    fixes[2].has_sigma = 1;
    fixes[2].sigma = 1;
    fixes[2].differential = 1;
    fixes[2].time_ms = 1000;
    expect(walk_stop_mean(fixes, 3, 1, 30, 10, &mean) == WALK_OK, "stop");
    expect(mean.ok && mean.n == 2 && mean.differential == 1, "one time and differential wins");
    expect(mean.east > 0.9 && mean.east < 1.1, "weighted mean");
    memset(fixes, 0, sizeof(fixes));
    fixes[0].sigma = 1;
    fixes[0].has_sigma = 1;
    fixes[0].time_ms = 0;
    fixes[1].time_ms = 1000;
    fixes[2].sigma = 1;
    fixes[2].has_sigma = 1;
    fixes[2].time_ms = 3000;
    expect(walk_stop_mean(fixes, 3, 0, 30, 10, &mean) == WALK_OK, "rho stop");
    expect(mean.ok && mean.n == 2 && mean.rho > 0.90 && mean.rho < 0.91, "rho uses the kept spacing");
    memset(fixes, 0, sizeof(fixes));
    fixes[0].east = 3;
    fixes[0].north = 4;
    fixes[0].sigma = 2.5;
    fixes[0].has_sigma = 1;
    fixes[0].alt = 9;
    fixes[0].v_sigma = 1.25;
    fixes[0].has_alt = 1;
    fixes[0].has_v_sigma = 1;
    fixes[0].time_ms = 0;
    expect(walk_stop_mean(fixes, 1, 1, 30, 10, &mean) == WALK_OK, "one sigma");
    expect(mean.ok && mean.accuracy == 2.5 && mean.vertical_accuracy == 1.25, "one fix with sigma is that sigma");
    memset(fixes, 0, sizeof(fixes));
    fixes[0].east = 1;
    fixes[0].north = 1;
    fixes[0].time_ms = 0;
    expect(walk_stop_mean(fixes, 1, 1, 30, 10, &mean) == WALK_OK, "one bare");
    expect(!mean.ok && !isfinite(mean.accuracy), "one fix with no sigma is not an anchor");
    memset(fixes, 0, sizeof(fixes));
    fixes[0].east = 1;
    fixes[0].north = 2;
    fixes[0].alt = 8;
    fixes[0].v_sigma = 1.5;
    fixes[0].has_alt = 1;
    fixes[0].has_v_sigma = 1;
    fixes[0].time_ms = 0;
    expect(walk_stop_mean(fixes, 1, 1, 30, 10, &mean) == WALK_OK, "vertical alone");
    expect(!mean.ok && !isfinite(mean.accuracy) && mean.has_alt && mean.vertical_accuracy == 1.5, "vertical sigma stands without a horizontal anchor");
    memset(fixes, 0, sizeof(fixes));
    fixes[0].east = 0;
    fixes[0].sigma = 2;
    fixes[0].has_sigma = 1;
    fixes[0].time_ms = 0;
    fixes[1].east = 4;
    fixes[1].sigma = 2;
    fixes[1].has_sigma = 1;
    fixes[1].time_ms = 1000;
    expect(walk_stop_mean(fixes, 2, 0, 30, 10, &mean) == WALK_OK, "equal weights");
    expect(mean.ok && mean.east > 1.99 && mean.east < 2.01, "equal weights meet in the middle");
    memset(fixes, 0, sizeof(fixes));
    fixes[0].sigma = 1;
    fixes[0].has_sigma = 1;
    fixes[0].time_ms = 0;
    fixes[1].sigma = 1;
    fixes[1].has_sigma = 1;
    fixes[1].time_ms = 1;
    expect(walk_stop_mean(fixes, 2, 0, 30, 10, &mean) == WALK_OK, "rho clamp");
    expect(mean.ok && mean.rho > 0.989 && mean.rho < 0.991, "rho clamps at 0.99");
    memset(fixes, 0, sizeof(fixes));
    {
        int k;
        for (k = 0; k < 10; k++) {
            fixes[k].east = k;
            fixes[k].sigma = 1;
            fixes[k].has_sigma = 1;
            fixes[k].time_ms = k;
        }
        for (k = 0; k < 10; k++) {
            fixes[10 + k].east = k;
            fixes[10 + k].sigma = 1;
            fixes[10 + k].has_sigma = 1;
            fixes[10 + k].has_alt = 1;
            fixes[10 + k].has_v_sigma = 1;
            fixes[10 + k].v_sigma = 1;
            fixes[10 + k].alt = 0;
            fixes[10 + k].time_ms = (int64_t)k * 30000;
        }
        expect(walk_stop_mean(fixes, 20, 0, 30, 10, &mean) == WALK_OK, "altitude rho");
        expect(mean.has_alt && mean.vertical_accuracy > 0.3 && mean.vertical_accuracy < 0.55, "altitude uses its own rho");
    }
    expect(walk_anchor_move(1, 2, 5, 5, 0, 2, 1, 0, 0.3) == 0, "better rank under 300 mm stays");
    expect(walk_anchor_move(1, 2, 5, 5, 0, 2, 1, 0.3, 0.3) == 1, "better rank moves with the mapped position");
    expect(walk_anchor_move(2, 1, 5, 1, 0, 2, 2, 1, 0.3) == 0, "worse rank stays");
    expect(walk_anchor_move(2, 2, 2.0, 1.0, 1, 2, 2, 0, 0.3) == 0, "accuracy alone does not move");
    expect(walk_anchor_move(2, 2, 2.0, 1.0, 1, 2, 2, 0.29, 0.3) == 0, "under 300 mm stays");
    expect(walk_anchor_move(2, 2, 2.0, 1.95, 1, 2, 2, 0.3, 0.3) == 1, "mapped move of the merge distance moves");
    expect(walk_anchor_move(2, 2, 2.0, 1.0, 1, 1, 2, 1, 0.3) == 0, "tie does not drop a grade");
    expect(walk_anchor_move(3, 5, 5.0, 9.0, 0, 1, 3, 0, 0.3) == 0, "better rank under 300 mm stays when the grade is lower");
    expect(walk_anchor_move(3, 5, 5.0, 9.0, 0, 1, 3, 0.3, 0.3) == 1, "better rank moves when the map moved");
    expect(walk_anchor_move(3, 3, 2.0, 1.0, 0, 3, 3, 0, 0.3) == 0, "same rank without a mapped move stays");
    pos[0] = 1;
    pos[1] = 2;
    pos[2] = 3;
    pos[3] = 4;
    walk_pos_publish(pos, 4);
    expect(walk_pos_read(got, 4) == 1, "position read");
    expect(got[0] == 1 && got[3] == 4, "position seqlock");
    walk_pos_test_stuck();
    got[0] = 9;
    expect(walk_pos_read(got, 4) == 0, "give-up read reports failure");
    expect(got[0] == 9, "give-up read does not return a pose");
    walk_pos_test_repair();
    walk_pos_test_churn();
    got[0] = 9;
    expect(walk_pos_read(got, 4) == 0, "changing even sequence reports failure");
    expect(got[0] == 9, "changing even sequence does not return a pose");
    walk_pos_test_repair();
    expect(walk_jni_len(12) == WALK_OK && walk_jni_len(1ull << 31) == WALK_ENCODE, "frame length that does not fit jint is encode");
    expect(walk_refilter_open(&filt, 100000) == WALK_OK, "refilter");
    expect(walk_refilter_step(filt, 8, &generation, &done) == WALK_OK, "step");
    expect(generation > 0, "generation published");
    walk_refilter_close(filt);
    expect_known_decode_failure_keeps_the_tail(dir);
    {
        char sigpath[512];
        struct stat st;
        Walk *sig = NULL;
        uint8_t *raw = NULL;
        long raw_n = 0;
        FILE *sfp;
        snprintf(sigpath, sizeof(sigpath), "%s/sig.wm", dir);
        remove(sigpath);
        expect(walk_open(&sig, sigpath, HEADER, 8 << 20) == WALK_OK, "sig open");
        {
            Val *note = val_new(BAG_MAP);
            val_put(note, "seq", i32(1));
            expect(append_val(sig, "note", note) == WALK_OK, "sig small");
        }
        {
            Val *map = val_new(BAG_MAP);
            Val *list = val_new(BAG_LIST);
            Val *one = bssid("aa:bb:cc:dd:ee:09", -20, 2412, NULL);
            char *big = (char *)malloc(60000);
            memset(big, 'B', 59999);
            big[59999] = 0;
            val_put(one, "capabilities", strv(big));
            free(big);
            list->kids = (Val **)calloc(1, sizeof(Val *));
            list->kids[0] = one;
            list->nkids = 1;
            val_put(map, "seq", i32(2));
            val_put(map, "bssids", list);
            expect(append_val(sig, "scan", map) == WALK_OK, "sig huge");
        }
        walk_close(sig);
        sfp = fopen(sigpath, "r+b");
        expect(sfp != NULL, "sig file");
        if (sfp != NULL) {
            int sh = 0;
            uint64_t send = 0;
            uint32_t slen;
            uint64_t second;
            fseek(sfp, 0, SEEK_END);
            raw_n = ftell(sfp);
            fseek(sfp, 0, SEEK_SET);
            raw = (uint8_t *)malloc((size_t)raw_n);
            expect(fread(raw, 1, (size_t)raw_n, sfp) == (size_t)raw_n, "sig slurp");
            while (sh + 11 <= raw_n && memcmp(raw + sh, "END-HEADER\n", 11) != 0) sh++;
            sh += 11;
            slen = ru32(raw + sh + 32);
            second = (uint64_t)sh + 32 + 10ull + slen;
            if (second + 8 < (uint64_t)raw_n) raw[second + 8] ^= 0xff;
            fseek(sfp, 0, SEEK_SET);
            fwrite(raw, 1, (size_t)raw_n, sfp);
            fclose(sfp);
            (void)send;
        }
        expect(stat(sigpath, &st) == 0 && st.st_size >= (1 << 18) && st.st_size <= (8 << 20), "huge record maps a large chunk");
        expect(st.st_blocks * 512 < (8 << 20), "the reservation is not allocated");
        sig = NULL;
        expect(walk_open(&sig, sigpath, HEADER, 8 << 20) == WALK_OK, "sig reopen");
        {
            Val *map = val_new(BAG_MAP);
            Val *list = val_new(BAG_LIST);
            Val *one = bssid("aa:bb:cc:dd:ee:0a", -20, 5180, "wide");
            char *big = (char *)malloc(20000);
            memset(big, 'C', 19999);
            big[19999] = 0;
            val_put(one, "capabilities", strv(big));
            free(big);
            list->kids = (Val **)calloc(1, sizeof(Val *));
            list->kids[0] = one;
            list->nkids = 1;
            val_put(map, "seq", i32(3));
            val_put(map, "bssids", list);
            expect(append_val(sig, "scan", map) == WALK_OK, "reopen append does not SIGBUS");
        }
        walk_close(sig);
        snprintf(sigpath, sizeof(sigpath), "%s/full-chunk.wm", dir);
        remove(sigpath);
        expect(walk_open(&sig, sigpath, HEADER, 1 << 20) == WALK_OK, "fallocate open");
        {
            Val *note = val_new(BAG_MAP);
            val_put(note, "seq", i32(1));
            expect(append_val(sig, "note", note) == WALK_OK, "fallocate first");
        }
        walk_test_fallocate(1);
        {
            Val *map = val_new(BAG_MAP);
            Val *list = val_new(BAG_LIST);
            Val *one = bssid("aa:bb:cc:dd:ee:0b", -20, 2412, NULL);
            char *big = (char *)malloc(8000);
            memset(big, 'D', 7999);
            big[7999] = 0;
            val_put(one, "capabilities", strv(big));
            free(big);
            list->kids = (Val **)calloc(1, sizeof(Val *));
            list->kids[0] = one;
            list->nkids = 1;
            val_put(map, "seq", i32(4));
            val_put(map, "bssids", list);
            expect(append_val(sig, "scan", map) == WALK_FULL, "fallocate failure is full");
        }
        walk_test_fallocate(0);
        walk_close(sig);
        snprintf(sigpath, sizeof(sigpath), "%s/refused-fallocate.wm", dir);
        remove(sigpath);
        sig = NULL;
        walk_test_fallocate_refuse(1);
        expect(walk_open(&sig, sigpath, HEADER, 1 << 20) == WALK_OK, "refused fallocate opens");
        {
            Val *note = val_new(BAG_MAP);
            val_put(note, "seq", i32(1));
            expect(append_val(sig, "note", note) == WALK_OK, "refused fallocate still reserves");
        }
        walk_close(sig);
        expect(stat(sigpath, &st) == 0 && st.st_size > 0, "refused fallocate grew the file");
        expect(st.st_blocks > 0, "refused fallocate wrote the reserved bytes");
        walk_test_fallocate_refuse(0);
        sig = NULL;
        expect(walk_open(&sig, sigpath, HEADER, 1 << 20) == WALK_OK, "reopen after written reserve");
        walk_close(sig);
        free(raw);
        {
            Val *odd = val_new(BAG_MAP);
            Val *list = val_new(BAG_LIST);
            Val *mhz5000 = bssid("aa:bb:cc:dd:ee:10", -40, 5000, NULL);
            Val *ghz60 = bssid("aa:bb:cc:dd:ee:11", -40, 60000, NULL);
            char *text = NULL;
            int text_n = 0;
            char *dump = NULL;
            int dump_n = 0;
            snprintf(sigpath, sizeof(sigpath), "%s/radio.wm", dir);
            remove(sigpath);
            expect(walk_open(&sig, sigpath, HEADER, 1 << 20) == WALK_OK, "radio open");
            list->kids = (Val **)calloc(2, sizeof(Val *));
            list->kids[0] = mhz5000;
            list->kids[1] = ghz60;
            list->nkids = 2;
            val_put(odd, "seq", i32(1));
            val_put(odd, "bssids", list);
            expect(append_val(sig, "scan", odd) == WALK_OK, "5000 and 60 GHz append");
            walk_close(sig);
            sfp = fopen(sigpath, "rb");
            fseek(sfp, 0, SEEK_END);
            raw_n = ftell(sfp);
            fseek(sfp, 0, SEEK_SET);
            raw = (uint8_t *)malloc((size_t)raw_n);
            fread(raw, 1, (size_t)raw_n, sfp);
            fclose(sfp);
            expect(walk_jsonl_scans(raw, (int)raw_n, &text, &text_n) == WALK_OK, "radio jsonl");
            expect(text != NULL && strstr(text, "5000000") != NULL, "5000 escapes and does not decode to 0");
            expect(text != NULL && strstr(text, "60000000") != NULL, "60 GHz round-trips in u32 kHz");
            expect(walk_dump(raw, (size_t)raw_n, 0, &dump, &dump_n) == WALK_OK, "dump radio");
            expect(dump != NULL && strstr(dump, "5000000") != NULL, "dump prints the record");
            free(text);
            free(dump);
            free(raw);
        }
        {
            char *dump = NULL;
            int dump_n = 0;
            uint8_t partial[8] = {1, 0, 0, 0};
            expect(walk_dump(file, 4, 0, &dump, &dump_n) != WALK_OK || dump_n == 0, "truncated length stops");
            free(dump);
            dump = NULL;
            expect(walk_dump(partial, sizeof(partial), 0, &dump, &dump_n) != WALK_OK || dump_n == 0, "short buffer stops");
            free(dump);
        }
        expect_dump_stops_and_resyncs(dir);
        expect_prefix_mismatch_fails(dir);
        expect_slots(dir);
    }
    {
        double one[4] = {4, 5, 2, 0.2};
        double ox = 1, oy = 1;
        double anchors[8] = {0, 0, 1, 0.1, 2, 0, 1, 0.1};
        double pose[6];
        double ax = 0, ay = 0;
        int spins;
        expect(walk_anchor_pose_solve(one, 1, &ox, &oy) == 0, "one range is not a pose");
        expect(walk_anchor_pose_solve(anchors, 2, &ax, &ay) == 1, "anchor pose");
        expect(ax > 0.8 && ax < 1.2 && ay > -0.3 && ay < 0.3, "two ranges meet");
        memset(pose, 0, sizeof(pose));
        walk_pos_anchor_offer(anchors, 2);
        for (spins = 0; spins < 200; spins++) {
            if (walk_pos_read(pose, 6) == 1 && pose[4] == 3) break;
            wm_sleep_us(1000);
        }
        expect(pose[4] == 3 && pose[1] > 0.8 && pose[1] < 1.2, "pose thread publishes the anchor pose");
        {
            double arpose[6] = {1, 5, 6, 0, 1, 2};
            walk_pos_publish(arpose, 6);
            walk_pos_anchor_offer(anchors, 2);
            for (spins = 0; spins < 200; spins++) {
                if (walk_pos_read(pose, 6) == 1 && pose[4] == 3) break;
                wm_sleep_us(1000);
            }
            expect(pose[4] == 3 && pose[1] > 0.8 && pose[1] < 1.2, "anchor pose is published over an AR pose");
        }
        expect(walk_pos_anchor_count() == 2, "two ranges stay in the offer");
        walk_pos_anchor_clear();
        expect(walk_pos_anchor_count() == 0, "an empty offer drops every range");
        walk_pos_anchor_offer(anchors, 2);
        expect(walk_pos_anchor_count() == 2, "a later offer fills the empty offer");
        walk_pos_anchor_stop();
    }
    free(file);
    free(jsonl);
    free(bags);
    if (failures != 0) {
        fprintf(stderr, "%d failures\n", failures);
        return 1;
    }
    printf("host walk engine ok\n");
    return 0;
}
