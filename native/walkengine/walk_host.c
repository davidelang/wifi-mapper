#define _GNU_SOURCE

#include "walk_engine.h"

#include "walk_bag.h"
#include "walk_crc.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static int failures;

static void expect(int cond, const char *msg) {
    if (!cond) {
        fprintf(stderr, "FAIL %s\n", msg);
        failures++;
    }
}

static const char HEADER[] =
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
    "band 2 bits: 0=2.4 1=5 2=6 3=escape\n"
    "width u8 code: 0=20 1=40 2=80 3=80+80 4=160 5=320 255=escape\n"
    "escape u16 freq_mhz, u16 center0_mhz, u16 center1_mhz, u8 raw_width; used when band is escape, including 5935 MHz and a non-standard channel\n"
    "capabilities u16 length then octets; 65535 means omitted; stored in full\n"
    "ies u32 count then id u16, body length u16, body octets; 4294967295 means omitted; stored in full\n"
    "rtt on the bssid: u8 present, then the rtt object\n"
    "bssid_tail presence bitmap of the bssid fields that are not in the compact prefix\n"
    "record scan 5 v u8 count seq i32 count utc_ms bytes i64 mono_us bytes i64 "
    "bssids list object (bssid bytes text rssi i8 dbm freq_mhz u16 mhz ssid bytes text channel_width bytes text "
    "center_freq0_mhz i32 mhz center_freq1_mhz i32 mhz capabilities bytes text "
    "ies list object (id i32 count hex bytes hex) rtt object (status bytes text distance_m f64 m attempts i32 count successes i32 count) "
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
        file[frames[1] + 6] = 0;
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
    expect(file != NULL && walk_parse(file, (int)file_n, &bags, &bags_n) == WALK_OK, "parse keep");
    expect(bags != NULL && ru32(bags) == 3, "checksum-valid known record stays, and so does the tail");
    expect(bags != NULL && find_i32(bags, bags_n, 1) && find_i32(bags, bags_n, 3), "notes around the record stay");
    free(bags);
    free(file);
    remove(path);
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
    StopFix fixes[3];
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
    expect(file != NULL && memcmp(file, "WMAP 2\n", 7) == 0, "magic");
    expect(walk_jsonl_scans(file, (int)file_n, &jsonl, &jsonl_n) == WALK_OK, "jsonl");
    expect(jsonl != NULL && strstr(jsonl, "uwb-peer") != NULL, "jsonl uwb");
    expect(jsonl != NULL && strstr(jsonl, "\"bssid\"") != NULL, "jsonl has a bssid on the radio");
    expect(jsonl != NULL && strstr(jsonl, "5935") != NULL, "escape freq");
    expect(jsonl != NULL && strstr(jsonl, "5960") != NULL, "6 GHz channel 2 is 5960");
    {
        const uint8_t lobby[] = {
            0xaa, 0xbb, 0xcc, 0xdd, 0xee, 0x01, 5, 'l', 'o', 'b', 'b', 'y', 0xd8, 1, 0x00, 0x01,
        };
        const uint8_t escape[] = {
            0xaa, 0xbb, 0xcc, 0xdd, 0xee, 0x02, 255, 0xc9, 2, 0x03, 0x00, 0x2f, 0x17,
        };
        expect(file != NULL && find_bytes(file, (int)file_n, lobby, (int)sizeof(lobby)), "ssid precedes rssi and the band is two bits");
        expect(file != NULL && find_bytes(file, (int)file_n, escape, (int)sizeof(escape)), "escape follows the packed band");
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
    expect(walk_anchor_move(1, 2, 5, 5, 0, 2, 1) == 1, "better rank moves");
    expect(walk_anchor_move(2, 1, 5, 1, 0, 2, 2) == 0, "worse rank stays");
    expect(walk_anchor_move(2, 2, 2.0, 1.0, 1, 2, 2) == 1, "same rank tighter accuracy moves");
    expect(walk_anchor_move(2, 2, 2.0, 1.95, 1, 2, 2) == 0, "tie inside 10 cm or 5 percent stays");
    expect(walk_anchor_move(2, 2, 2.0, 1.0, 1, 1, 2) == 0, "tie does not drop a grade");
    expect(walk_anchor_move(3, 5, 5.0, 9.0, 0, 1, 3) == 1, "better rank moves when the grade is lower");
    expect(walk_anchor_move(3, 3, 2.0, 1.0, 0, 3, 3) == 0, "same rank without a venue tie stays");
    pos[0] = 1;
    pos[1] = 2;
    pos[2] = 3;
    pos[3] = 4;
    walk_pos_publish(pos, 4);
    walk_pos_read(got, 4);
    expect(got[0] == 1 && got[3] == 4, "position seqlock");
    expect(walk_refilter_open(&filt, 100000) == WALK_OK, "refilter");
    expect(walk_refilter_step(filt, 8, &generation, &done) == WALK_OK, "step");
    expect(generation > 0, "generation published");
    walk_refilter_close(filt);
    expect_known_decode_failure_keeps_the_tail(dir);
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
