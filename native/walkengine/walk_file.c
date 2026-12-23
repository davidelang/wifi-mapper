#define _FILE_OFFSET_BITS 64
#define _GNU_SOURCE

#include "walk_engine.h"

#include "walk_bag.h"
#include "walk_codec.h"
#include "walk_schema.h"
#include "wm_clock.h"

#include <errno.h>
#include <fcntl.h>
#include <math.h>
#include <limits.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

typedef struct MapPose MapPose;
typedef struct PoseChunk PoseChunk;
static void note_live_scan(Walk *w, const Val *val);
static void refresh_live_scan(Walk *w, const Val *val);

/* The file reader does not link the solver. The engine library does, and that definition wins. */
extern void walk_place_apply_fill(void *walk, const uint8_t *bag, int bag_len) __attribute__((weak));

enum { WALK_HANDLES = 64, POSE_SLOTS = 32, CHUNK_CAP = 64 * 1024 * 1024, RATE_WINDOW_MS = 60000 };

static Walk *handles[WALK_HANDLES];
static pthread_mutex_t handle_mu = PTHREAD_MUTEX_INITIALIZER;
static int fallocate_fail;
static int fallocate_refuse;
static int decode_failures;

void walk_test_fallocate(int fail) { fallocate_fail = fail ? 1 : 0; }

void walk_test_fallocate_refuse(int refuse) { fallocate_refuse = refuse ? 1 : 0; }

int walk_decode_failures(void) { return decode_failures; }

void walk_decode_failures_reset(void) { decode_failures = 0; }

int walk_handle_add(Walk *w) {
    int i;
    if (w == NULL) return -WALK_ENCODE;
    pthread_mutex_lock(&handle_mu);
    for (i = 0; i < WALK_HANDLES; i++) {
        if (handles[i] == NULL) {
            handles[i] = w;
            pthread_mutex_unlock(&handle_mu);
            return i + 1;
        }
    }
    pthread_mutex_unlock(&handle_mu);
    return -WALK_FULL;
}

Walk *walk_handle_get(int id) {
    Walk *w = NULL;
    if (id <= 0 || id > WALK_HANDLES) return NULL;
    pthread_mutex_lock(&handle_mu);
    w = handles[id - 1];
    pthread_mutex_unlock(&handle_mu);
    return w;
}

void walk_handle_release(int id) {
    if (id <= 0 || id > WALK_HANDLES) return;
    pthread_mutex_lock(&handle_mu);
    handles[id - 1] = NULL;
    pthread_mutex_unlock(&handle_mu);
}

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

typedef struct ScanSlot {
    int32_t seq;
    uint64_t payload_off;
    uint8_t *fixed_ptr;
    uint32_t payload_len;
    uint32_t bssid_count;
} ScanSlot;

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
    int scan_n;
    PoseChunk *live_head;
    PoseChunk *live_tail;
    int nposes_build;
    int nposes_pub;
    uint64_t largest_record;
    uint64_t rate_bytes;
    uint64_t window_start_ms;
    uint64_t snap_bytes;
    uint64_t snap_ms;
    int window_ready;
    Buf scratch_payload;
    Buf scratch_frame;
    char cur_device[128];
    char cur_run[128];
    char cur_level[128];
    int64_t t0_ms;
    ScanSlot *scans;
    int nscans;
    int cscans;
    int scan_calc_off;
    int scan_bssids_off;
    int scan_bssid_stride;
    int scan_bssid_rtt_off;
    int scan_bssid_uwb_off;
};

struct MapPose {
    int seq;
    int scan_i;
    int64_t utc_ms;
    double x;
    double y;
    int rssi;
    int freq;
    unsigned char width;
    unsigned char gen;
    int unplaced;
    char frame[32];
    char level[128];
    char run[128];
    char bssid[32];
    char ssid[128];
};

typedef struct {
    char level[128];
    double origin_lat;
    double origin_lon;
    unsigned char have_origin;
    double first_lat;
    double first_lon;
    unsigned char have_first;
} LevelGpsOrig;

struct PoseChunk {
    MapPose row[POSE_SLOTS];
    PoseChunk *next;
};

struct WalkRead {
    int fd;
    void *map;
    size_t len;
    Schema *schema;
    uint64_t end;
    uint64_t cursor;
    MapPose *poses;
    int nposes;
    int cposes;
    int scan_n;
    int max_seq;
    int indexed;
    uint8_t *index_blob;
    int index_len;
    char cur_device[128];
    char cur_run[128];
    char cur_level[128];
    int64_t t0_ms;
    LevelGpsOrig *gps_lvls;
    int ngps_lvls;
    int cgps_lvls;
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
    uint32_t generation = ru32(slot + 8);
    if (generation == 0) return 0;
    *end = value;
    *gen = generation;
    return 1;
}

static void write_slot(uint8_t *slot, uint64_t end, uint32_t gen) {
    wu64(slot, end);
    __sync_synchronize();
    wu32(slot + 8, gen);
    __sync_synchronize();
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

static uint64_t page_round(uint64_t n) {
    long page = page_size();
    return (n + (uint64_t)page - 1) & ~((uint64_t)page - 1);
}

static uint64_t next_pow2(uint64_t v) {
    if (v <= 1) return 1;
    v--;
    v |= v >> 1;
    v |= v >> 2;
    v |= v >> 4;
    v |= v >> 8;
    v |= v >> 16;
    v |= v >> 32;
    return v + 1;
}

static int write_reserve(int fd, off_t off, off_t len) {
    char buf[65536];
    off_t left = len;
    memset(buf, 0, sizeof(buf));
    while (left > 0) {
        size_t n = left > (off_t)sizeof(buf) ? sizeof(buf) : (size_t)left;
        ssize_t w = pwrite(fd, buf, n, off);
        if (w < 0) {
            if (errno == EINTR) continue;
            return errno != 0 ? errno : EIO;
        }
        if (w == 0) return ENOSPC;
        off += w;
        left -= w;
    }
    return 0;
}

static int do_fallocate(int fd, off_t off, off_t len) {
    int rc;
    if (len <= 0) return 0;
    if (fallocate_fail) return ENOSPC;
    if (fallocate_refuse) return write_reserve(fd, off, len);
    rc = posix_fallocate(fd, off, len);
    if (rc == 0) return 0;
    if (rc == EOPNOTSUPP || rc == ENOTSUP || rc == ENOSYS || rc == EINVAL) return write_reserve(fd, off, len);
    return rc;
}

static int map_gap(Walk *w, uint64_t want) {
    uint64_t from = w->mapped;
    void *m;
    if (want < from) return WALK_IO;
    if (want == from) return WALK_OK;
    if (want > w->reserve) return WALK_FULL;
    if (do_fallocate(w->fd, (off_t)from, (off_t)(want - from)) != 0) return WALK_FULL;
    m = mmap((uint8_t *)w->base + from, (size_t)(want - from), PROT_READ | PROT_WRITE, MAP_FIXED | MAP_SHARED, w->fd, (off_t)from);
    if (m == MAP_FAILED) return WALK_IO;
    w->mapped = want;
    return WALK_OK;
}

static int map_initial(Walk *w, uint64_t logical) {
    struct stat st;
    uint64_t want;
    uint64_t have;
    if (fstat(w->fd, &st) != 0) return WALK_IO;
    have = (uint64_t)st.st_size;
    want = page_round(logical == 0 ? (uint64_t)page_size() : logical);
    if (want > w->reserve) return WALK_FULL;
    if (want > have) {
        if (do_fallocate(w->fd, (off_t)have, (off_t)(want - have)) != 0) return WALK_FULL;
    }
    if (want == 0) return WALK_OK;
    {
        void *m = mmap(w->base, (size_t)want, PROT_READ | PROT_WRITE, MAP_FIXED | MAP_SHARED, w->fd, 0);
        if (m == MAP_FAILED) return WALK_IO;
    }
    w->mapped = want;
    return WALK_OK;
}

static uint64_t choose_chunk(const Walk *w, uint64_t record_len) {
    long page = page_size();
    uint64_t floor = 4096;
    uint64_t biggest = w->largest_record;
    uint64_t target;
    uint64_t paged;
    if (record_len > biggest) biggest = record_len;
    if (biggest > (uint64_t)CHUNK_CAP / 4) biggest = (uint64_t)CHUNK_CAP / 4;
    if (4 * biggest > floor) floor = 4 * biggest;
    target = floor;
    if (w->window_ready && w->snap_ms > 0) {
        target = w->snap_bytes * 120000ull / w->snap_ms;
    }
    if (target < floor) target = floor;
    if (target > (uint64_t)CHUNK_CAP) target = (uint64_t)CHUNK_CAP;
    target = next_pow2(target);
    paged = (target + (uint64_t)page - 1) & ~((uint64_t)page - 1);
    if (paged != target) target = next_pow2(paged);
    if (target > (uint64_t)CHUNK_CAP) target = (uint64_t)CHUNK_CAP;
    if (target < floor && floor <= (uint64_t)CHUNK_CAP) {
        target = next_pow2(floor);
        if (target > (uint64_t)CHUNK_CAP) target = (uint64_t)CHUNK_CAP;
    }
    return target;
}

static int ensure_mapped(Walk *w, uint64_t need, uint64_t record_len) {
    uint64_t chunk;
    uint64_t want;
    if (need > w->reserve) return WALK_FULL;
    if (need <= w->mapped) return WALK_OK;
    if (record_len > (uint64_t)CHUNK_CAP) return WALK_FULL;
    chunk = choose_chunk(w, record_len);
    want = w->mapped + chunk;
    if (want < w->mapped) return WALK_FULL;
    if (want > w->reserve) want = w->reserve;
    if (want < need) return WALK_FULL;
    return map_gap(w, want);
}

static uint64_t mono_ms(void) {
    return wm_mono_ms();
}

static void note_rate(Walk *w, uint64_t nbytes) {
    uint64_t now = mono_ms();
    if (w->window_start_ms == 0) w->window_start_ms = now;
    if (now - w->window_start_ms >= (uint64_t)RATE_WINDOW_MS) {
        w->snap_bytes = w->rate_bytes;
        w->snap_ms = now - w->window_start_ms;
        if (w->snap_ms == 0) w->snap_ms = 1;
        w->window_ready = 1;
        w->rate_bytes = 0;
        w->window_start_ms = now;
    }
    w->rate_bytes += nbytes;
}

static int publish(Walk *w, uint64_t end) {
    int slot = w->active_slot == 0 ? 1 : 0;
    uint8_t *base = (uint8_t *)w->base;
    uint32_t gen = w->generation + 1;
    if (gen == 0) gen = 1;
    write_slot(base + w->schema->text_len + (uint64_t)slot * 12ull, end, gen);
    w->active_slot = slot;
    w->generation = gen;
    w->end = end;
    w->unsynced++;
    return WALK_OK;
}

static uint64_t records_begin(const Schema *schema) {
    return (uint64_t)schema->text_len + 24ull;
}

static void copy_cap(char *dst, int cap, const char *src) {
    int n;
    if (src == NULL) src = "";
    n = (int)strlen(src);
    if (n >= cap) n = cap - 1;
    memcpy(dst, src, (size_t)n);
    dst[n] = 0;
}

static const char *vstr(const Val *v) {
    if (v == NULL || v->tag != BAG_STR || v->s == NULL) return "";
    return v->s;
}

static int vint(const Val *v, int fallback) {
    if (v == NULL) return fallback;
    if (v->tag == BAG_I32 || v->tag == BAG_I64 || v->tag == BAG_BOOL) return (int)v->i;
    if (v->tag == BAG_F64) return (int)v->d;
    return fallback;
}

static int64_t vi64(const Val *v) {
    if (v == NULL) return 0;
    if (v->tag == BAG_I64 || v->tag == BAG_I32 || v->tag == BAG_BOOL) return v->i;
    if (v->tag == BAG_F64) return (int64_t)v->d;
    return 0;
}

static double vf64(const Val *v) {
    if (v == NULL) return 0;
    if (v->tag == BAG_F64) return v->d;
    if (v->tag == BAG_I32 || v->tag == BAG_I64) return (double)v->i;
    return 0;
}

static int add_pose(WalkRead *r, const MapPose *row) {
    if (r->nposes == r->cposes) {
        int cap = r->cposes == 0 ? 16 : r->cposes * 2;
        MapPose *next = (MapPose *)realloc(r->poses, (size_t)cap * sizeof(MapPose));
        if (next == NULL) return -1;
        r->poses = next;
        r->cposes = cap;
    }
    r->poses[r->nposes++] = *row;
    return 0;
}

static void local_meters(double lat, double lon, double lat0, double lon0, double *east, double *north) {
    const double r = 6378137.0;
    const double rad = 3.141592653589793 / 180.0;
    *north = (lat - lat0) * rad * r;
    *east = (lon - lon0) * rad * r * cos(lat0 * rad);
}

static LevelGpsOrig *gps_lvl(WalkRead *r, const char *level) {
    int i;
    if (r == NULL || level == NULL || level[0] == 0) return NULL;
    for (i = 0; i < r->ngps_lvls; i++) {
        if (strcmp(r->gps_lvls[i].level, level) == 0) return &r->gps_lvls[i];
    }
    if (r->ngps_lvls >= r->cgps_lvls) {
        int cap = r->cgps_lvls == 0 ? 8 : r->cgps_lvls * 2;
        LevelGpsOrig *next = (LevelGpsOrig *)realloc(r->gps_lvls, (size_t)cap * sizeof(LevelGpsOrig));
        if (next == NULL) return NULL;
        r->gps_lvls = next;
        r->cgps_lvls = cap;
    }
    memset(&r->gps_lvls[r->ngps_lvls], 0, sizeof(LevelGpsOrig));
    copy_cap(r->gps_lvls[r->ngps_lvls].level, (int)sizeof(r->gps_lvls[r->ngps_lvls].level), level);
    r->ngps_lvls++;
    return &r->gps_lvls[r->ngps_lvls - 1];
}

static void note_level_gps_origin(WalkRead *r, const char *level, double lat, double lon) {
    LevelGpsOrig *g;
    if (r == NULL || level == NULL || level[0] == 0) return;
    if (lat != lat || lon != lon) return;
    g = gps_lvl(r, level);
    if (g == NULL) return;
    g->origin_lat = lat;
    g->origin_lon = lon;
    g->have_origin = 1;
}

static void note_level_first_fix(WalkRead *r, const char *level, double lat, double lon) {
    LevelGpsOrig *g;
    if (r == NULL || level == NULL || level[0] == 0) return;
    if (lat != lat || lon != lon) return;
    g = gps_lvl(r, level);
    if (g == NULL || g->have_first) return;
    g->first_lat = lat;
    g->first_lon = lon;
    g->have_first = 1;
}

static int scan_gps_latlon(const Val *scan, double *lat, double *lon) {
    const Val *gps = val_map_get(scan, "gps");
    const Val *la;
    const Val *lo;
    if (gps != NULL && gps->tag == BAG_MAP) {
        la = val_map_get(gps, "lat");
        lo = val_map_get(gps, "lon");
        if (la == NULL || lo == NULL) {
            la = val_map_get(gps, "latitude");
            lo = val_map_get(gps, "longitude");
        }
        if (la != NULL && lo != NULL) {
            *lat = vf64(la);
            *lon = vf64(lo);
            if (*lat == *lat && *lon == *lon) return 1;
        }
    }
    {
        const Val *loc = val_map_get(scan, "location");
        if (loc == NULL || loc->tag != BAG_MAP) return 0;
        la = val_map_get(loc, "latitude");
        lo = val_map_get(loc, "longitude");
        if (la == NULL || lo == NULL) {
            gps = val_map_get(loc, "gps");
            if (gps == NULL || gps->tag != BAG_MAP) return 0;
            la = val_map_get(gps, "lat");
            lo = val_map_get(gps, "lon");
            if (la == NULL) la = val_map_get(gps, "latitude");
            if (lo == NULL) lo = val_map_get(gps, "longitude");
        }
        if (la == NULL || lo == NULL) return 0;
        *lat = vf64(la);
        *lon = vf64(lo);
        if (*lat != *lat || *lon != *lon) return 0;
        return 1;
    }
}

static int pose_xy(const Val *scan, WalkRead *r, double *x, double *y, char *frame, int cap) {
    const Val *mx = val_map_get(scan, "map_x");
    const Val *my = val_map_get(scan, "map_y");
    const char *good;
    if (mx != NULL && my != NULL) {
        *x = vf64(mx);
        *y = vf64(my);
        copy_cap(frame, cap, "map");
        return 1;
    }
    good = vstr(val_map_get(scan, "good_source"));
    if (strcmp(good, "arcore") == 0) {
        const Val *ar = val_map_get(scan, "arcore");
        const Val *pose = ar == NULL ? NULL : val_map_get(ar, "pose");
        if (pose == NULL || strcmp(vstr(val_map_get(ar, "tracking")), "TRACKING") != 0) return 0;
        *x = vf64(val_map_get(pose, "tx"));
        *y = -vf64(val_map_get(pose, "tz"));
        snprintf(frame, (size_t)cap, "ar:%d", vint(val_map_get(ar, "generation"), 0));
        return 1;
    }
    if (strcmp(good, "steps") == 0) {
        const Val *steps = val_map_get(scan, "steps");
        if (steps == NULL) return 0;
        *x = vf64(val_map_get(steps, "x"));
        *y = vf64(val_map_get(steps, "y"));
        copy_cap(frame, cap, "steps");
        return 1;
    }
    if (strcmp(good, "gps") == 0) {
        const Val *east = val_map_get(scan, "gps_east_m");
        const Val *north = val_map_get(scan, "gps_north_m");
        if (east == NULL || north == NULL) return 0;
        *x = vf64(east);
        *y = vf64(north);
        copy_cap(frame, cap, "gps");
        return 1;
    }
    {
        const Val *steps = val_map_get(scan, "steps");
        if (steps != NULL && steps->tag == BAG_MAP && val_map_get(steps, "x") != NULL) {
            *x = vf64(val_map_get(steps, "x"));
            *y = vf64(val_map_get(steps, "y"));
            copy_cap(frame, cap, "steps");
            return 1;
        }
    }
    {
        const Val *pose = val_map_get(scan, "pose");
        if (pose == NULL) pose = val_map_get(scan, "arcore");
        if (pose != NULL && pose->tag == BAG_MAP && val_map_get(pose, "pose") != NULL) pose = val_map_get(pose, "pose");
        if (pose != NULL && pose->tag == BAG_MAP && val_map_get(pose, "tx") != NULL) {
            *x = vf64(val_map_get(pose, "tx"));
            *y = -vf64(val_map_get(pose, "tz"));
            snprintf(frame, (size_t)cap, "ar:%d", vint(val_map_get(scan, "segment_id"), 0));
            return 1;
        }
    }
    {
        double lat = 0;
        double lon = 0;
        const char *level;
        LevelGpsOrig *g;
        double lat0;
        double lon0;
        if (scan_gps_latlon(scan, &lat, &lon)) {
            level = vstr(val_map_get(scan, "level"));
            if (level[0] == 0 && r != NULL) level = r->cur_level;
            if (level[0] != 0) note_level_first_fix(r, level, lat, lon);
            g = gps_lvl(r, level);
            if (g != NULL) {
                if (g->have_origin) {
                    lat0 = g->origin_lat;
                    lon0 = g->origin_lon;
                } else if (g->have_first) {
                    lat0 = g->first_lat;
                    lon0 = g->first_lon;
                } else {
                    g = NULL;
                }
                if (g != NULL) {
                    local_meters(lat, lon, lat0, lon0, x, y);
                    copy_cap(frame, cap, "gps");
                    return 1;
                }
            }
        }
    }
    return 0;
}

static int freq_from_obs(const Val *obs) {
    int mhz = vint(val_map_get(obs, "freq_mhz"), 0);
    int band;
    int off;
    static const int base[4] = {2400, 4900, 5925, 56000};
    if (mhz != 0) return mhz;
    mhz = vint(val_map_get(obs, "freq_khz"), 0) / 1000;
    if (mhz != 0) return mhz;
    band = vint(val_map_get(obs, "band"), -1);
    off = vint(val_map_get(obs, "freq"), -1);
    if (off < 0) off = vint(val_map_get(obs, "off"), -1);
    if (band < 0 || band > 3 || off < 0 || off >= 65535) return 0;
    return base[band] + off;
}

static int capture_scan(WalkRead *r, const Val *scan) {
    MapPose row;
    double x = 0;
    double y = 0;
    char frame[32];
    int placed;
    int scan_i = r->scan_n++;
    const Val *list;
    const char *level;
    const char *run;
    frame[0] = 0;
    placed = pose_xy(scan, r, &x, &y, frame, (int)sizeof(frame));
    memset(&row, 0, sizeof(row));
    row.seq = vint(val_map_get(scan, "seq"), 0);
    row.scan_i = scan_i;
    if (val_map_get(scan, "utc_ms") != NULL) {
        row.utc_ms = vi64(val_map_get(scan, "utc_ms"));
    } else if (r->t0_ms != 0) {
        row.utc_ms = r->t0_ms + vi64(val_map_get(scan, "t"));
    }
    row.x = x;
    row.y = y;
    row.unplaced = val_truth(val_map_get(scan, "unplaced")) || !placed;
    copy_cap(row.frame, (int)sizeof(row.frame), frame);
    level = vstr(val_map_get(scan, "level"));
    if (level[0] == 0) level = r->cur_level;
    copy_cap(row.level, (int)sizeof(row.level), level);
    run = vstr(val_map_get(scan, "source_run"));
    if (run[0] == 0) run = vstr(val_map_get(scan, "run"));
    if (run[0] == 0) run = r->cur_run;
    copy_cap(row.run, (int)sizeof(row.run), run);
    list = val_map_get(scan, "bssids");
    if (list != NULL && list->tag == BAG_LIST && list->nkids > 0) {
        int i;
        for (i = 0; i < list->nkids; i++) {
            const Val *obs = list->kids[i];
            MapPose one = row;
            if (obs == NULL || obs->tag != BAG_MAP) continue;
            one.rssi = vint(val_map_get(obs, "rssi"), 0);
            one.freq = freq_from_obs(obs);
            copy_cap(one.bssid, (int)sizeof(one.bssid), vstr(val_map_get(obs, "bssid")));
            copy_cap(one.ssid, (int)sizeof(one.ssid), vstr(val_map_get(obs, "ssid")));
            one.width = (unsigned char)vint(val_map_get(obs, "width"), 0);
            one.gen = (unsigned char)vint(val_map_get(obs, "gen"), 0);
            if (add_pose(r, &one) != 0) return -1;
        }
        return 0;
    }
    return add_pose(r, &row);
}

static void live_add(Walk *w, const MapPose *row) {
    int slot = w->nposes_build % POSE_SLOTS;
    if (slot == 0) {
        PoseChunk *chunk = (PoseChunk *)calloc(1, sizeof(PoseChunk));
        if (chunk == NULL) return;
        if (w->live_tail == NULL) {
            __atomic_store_n(&w->live_head, chunk, __ATOMIC_RELEASE);
            w->live_tail = chunk;
        } else {
            __atomic_store_n(&w->live_tail->next, chunk, __ATOMIC_RELEASE);
            w->live_tail = chunk;
        }
    }
    if (w->live_tail == NULL) return;
    w->live_tail->row[slot] = *row;
    w->nposes_build++;
}

static void note_live_scan(Walk *w, const Val *val) {
    WalkRead scratch;
    int i;
    memset(&scratch, 0, sizeof(scratch));
    scratch.scan_n = w->scan_n;
    copy_cap(scratch.cur_device, (int)sizeof(scratch.cur_device), w->cur_device);
    copy_cap(scratch.cur_run, (int)sizeof(scratch.cur_run), w->cur_run);
    copy_cap(scratch.cur_level, (int)sizeof(scratch.cur_level), w->cur_level);
    scratch.t0_ms = w->t0_ms;
    if (capture_scan(&scratch, val) != 0) {
        free(scratch.poses);
        return;
    }
    w->scan_n = scratch.scan_n;
    for (i = 0; i < scratch.nposes; i++) live_add(w, &scratch.poses[i]);
    __atomic_store_n(&w->nposes_pub, w->nposes_build, __ATOMIC_RELEASE);
    free(scratch.poses);
}

/* Replace the published pose for this seq. A placeable fill overwrites; it does not add a second row. */
static void refresh_live_scan(Walk *w, const Val *val) {
    double x = 0;
    double y = 0;
    char frame[32];
    int seq;
    int hits = 0;
    int left;
    PoseChunk *chunk;
    frame[0] = 0;
    if (!pose_xy(val, NULL, &x, &y, frame, (int)sizeof(frame))) return;
    seq = vint(val_map_get(val, "seq"), 0);
    left = w->nposes_pub;
    chunk = w->live_head;
    while (left > 0 && chunk != NULL) {
        int take = left < POSE_SLOTS ? left : POSE_SLOTS;
        int i;
        for (i = 0; i < take; i++) {
            if (chunk->row[i].seq != seq) continue;
            chunk->row[i].x = x;
            chunk->row[i].y = y;
            copy_cap(chunk->row[i].frame, (int)sizeof(chunk->row[i].frame), frame);
            chunk->row[i].unplaced = 0;
            hits++;
        }
        left -= take;
        chunk = chunk->next;
    }
    if (hits == 0) note_live_scan(w, val);
}

static int put_zstr(Buf *b, const char *s) {
    int n = s == NULL ? 0 : (int)strlen(s);
    if (n > 65535) n = 65535;
    if (buf_u16(b, (unsigned)n) != 0) return -1;
    return buf_bytes(b, s == NULL ? "" : s, n);
}

/* Fixed slot. Type code 30 is not a schema record. Two banks; generation 0 is empty. No per-bank CRC. */
enum { SLOT_CODE = 30 };

static int slot_bank_ok(const uint8_t *bank, uint32_t cap, uint32_t *score, uint32_t *gen, const uint8_t **data, uint32_t *len) {
    uint32_t g1;
    uint32_t g2;
    uint32_t n;
    uint32_t sc;
    if (cap > 16u * 1024u * 1024u) return 0;
    g1 = ru32(bank + 8u + cap);
    __atomic_thread_fence(__ATOMIC_ACQUIRE);
    n = ru32(bank);
    sc = ru32(bank + 4u + cap);
    __atomic_thread_fence(__ATOMIC_ACQUIRE);
    g2 = ru32(bank + 8u + cap);
    if (g1 != g2 || g1 == 0 || sc == 0) return 0;
    if (n > cap) return 0;
    *score = sc;
    *gen = g1;
    *data = bank + 4;
    *len = n;
    return 1;
}

static int emit_reserved_slot(Buf *bags, const uint8_t *frame, int frame_len, int *count) {
    uint32_t length;
    uint32_t cap;
    int kind;
    const uint8_t *payload;
    const uint8_t *best = NULL;
    uint32_t best_len = 0;
    uint32_t best_score = 0;
    uint32_t best_gen = 0;
    int bank;
    const char *name;
    if (frame_len < 6) return 0;
    length = ru32(frame);
    if ((int)length + 6 != frame_len) return 0;
    payload = frame + 6;
    if (length < 10) return 0;
    kind = payload[0] | (payload[1] << 8);
    cap = ru32(payload + 6);
    if (cap > 16u * 1024u * 1024u) return 0;
    if (10u + 2u * (cap + 12u) != length) return 0;
    for (bank = 0; bank < 2; bank++) {
        const uint8_t *data = NULL;
        uint32_t n = 0;
        uint32_t score = 0;
        uint32_t gen = 0;
        const uint8_t *at = payload + 10u + (uint32_t)bank * (cap + 12u);
        if (!slot_bank_ok(at, cap, &score, &gen, &data, &n)) continue;
        if (best == NULL || score > best_score || (score == best_score && gen > best_gen)) {
            best = data;
            best_len = n;
            best_score = score;
            best_gen = gen;
        }
    }
    if (best == NULL) return 0;
    name = kind == 2 ? "placement" : "scan_fill";
    if (put_named_bag(bags, name, best, (int)best_len) != 0) return -1;
    *count += 1;
    return 0;
}

static int write_slot_frame(Walk *w, int kind, uint32_t link, uint32_t cap) {
    uint32_t payload_len = 10u + 2u * (cap + 12u);
    uint32_t frame_len = payload_len + 6u;
    uint8_t *frame;
    uint8_t *payload;
    int rc;
    if (cap == 0 || cap > 16u * 1024u * 1024u) return WALK_ENCODE;
    if (w->end > w->reserve || (uint64_t)frame_len > w->reserve - w->end) return WALK_FULL;
    rc = ensure_mapped(w, w->end + frame_len, frame_len);
    if (rc != WALK_OK) return rc;
    frame = (uint8_t *)w->base + w->end;
    memset(frame, 0, frame_len);
    wu32(frame, payload_len);
    frame[4] = (uint8_t)SLOT_CODE;
    frame[5] = (uint8_t)(SLOT_CODE >> 8);
    payload = frame + 6;
    payload[0] = (uint8_t)kind;
    payload[1] = (uint8_t)(kind >> 8);
    wu32(payload + 2, link);
    wu32(payload + 6, cap);
    __sync_synchronize();
    publish(w, w->end + frame_len);
    note_rate(w, frame_len);
    if ((uint64_t)frame_len > w->largest_record) w->largest_record = frame_len;
    return WALK_OK;
}

static uint8_t *find_slot(Walk *w, int kind, uint32_t link, uint32_t *cap_out) {
    uint8_t *base = (uint8_t *)w->base;
    uint64_t cursor = records_begin(w->schema);
    uint64_t limit = w->end;
    while (cursor + 6 <= limit) {
        uint32_t length = ru32(base + cursor);
        uint64_t frame = 6ull + (uint64_t)length;
        int type;
        uint32_t slot_kind;
        uint32_t slot_link;
        uint32_t cap;
        if (frame < 6 || cursor + frame > limit) break;
        type = base[cursor + 4] | (base[cursor + 5] << 8);
        if (type == SLOT_CODE && length >= 10) {
            slot_kind = base[cursor + 6] | (base[cursor + 7] << 8);
            slot_link = ru32(base + cursor + 8);
            cap = ru32(base + cursor + 12);
            if (slot_kind == (uint32_t)kind && slot_link == link && 10u + 2u * (cap + 12u) == length) {
                if (cap_out != NULL) *cap_out = cap;
                return base + cursor;
            }
        }
        cursor += frame;
    }
    return NULL;
}

int walk_reserve_slot(Walk *w, int kind, uint32_t link, uint32_t cap) {
    int rc;
    if (w == NULL || (kind != 1 && kind != 2) || link == 0 || cap == 0) return WALK_ENCODE;
    pthread_mutex_lock(&w->lock);
    if (find_slot(w, kind, link, NULL) != NULL) {
        pthread_mutex_unlock(&w->lock);
        return WALK_OK;
    }
    rc = write_slot_frame(w, kind, link, cap);
    pthread_mutex_unlock(&w->lock);
    return rc;
}

int walk_fill_slot(Walk *w, int kind, uint32_t link, const uint8_t *payload, int payload_len, uint32_t score) {
    uint8_t *frame;
    uint8_t *body;
    uint32_t cap = 0;
    uint32_t best_score = 0;
    uint32_t best_gen = 0;
    int bank;
    int target;
    uint8_t *dest;
    uint32_t gen;
    if (w == NULL || payload == NULL || payload_len < 0 || score == 0) return WALK_ENCODE;
    pthread_mutex_lock(&w->lock);
    frame = find_slot(w, kind, link, &cap);
    if (frame == NULL) {
        pthread_mutex_unlock(&w->lock);
        return WALK_ENCODE;
    }
    if ((uint32_t)payload_len > cap) {
        pthread_mutex_unlock(&w->lock);
        return WALK_FULL;
    }
    body = frame + 6;
    for (bank = 0; bank < 2; bank++) {
        const uint8_t *data = NULL;
        uint32_t n = 0;
        uint32_t sc = 0;
        uint32_t g = 0;
        uint8_t *at = body + 10u + (uint32_t)bank * (cap + 12u);
        if (!slot_bank_ok(at, cap, &sc, &g, &data, &n)) continue;
        if (sc > best_score || (sc == best_score && g > best_gen)) {
            best_score = sc;
            best_gen = g;
        }
    }
    if (score <= best_score) {
        pthread_mutex_unlock(&w->lock);
        return WALK_OK;
    }
    target = 0;
    if (best_gen != 0) {
        uint8_t *b0 = body + 10u;
        uint32_t g0 = ru32(b0 + 8u + cap);
        target = (g0 == best_gen) ? 1 : 0;
    }
    dest = body + 10u + (uint32_t)target * (cap + 12u);
    memset(dest, 0, cap + 12u);
    wu32(dest, (uint32_t)payload_len);
    memcpy(dest + 4, payload, (size_t)payload_len);
    wu32(dest + 4u + cap, score);
    __sync_synchronize();
    gen = best_gen + 1;
    if (gen == 0) gen = 1;
    wu32(dest + 8u + cap, gen);
    __sync_synchronize();
    if (kind == 1) {
        Val *filled = NULL;
        int used = 0;
        if (bag_parse(payload, payload_len, &filled, &used) == 0 && filled != NULL) {
            refresh_live_scan(w, filled);
            if (walk_place_apply_fill != NULL) walk_place_apply_fill(w, payload, payload_len);
        }
        val_free(filled);
    }
    pthread_mutex_unlock(&w->lock);
    return WALK_OK;
}

static Val *seg_i32(int v) {
    Val *n = val_new(BAG_I32);
    if (n != NULL) n->i = v;
    return n;
}

static Val *seg_i64(int64_t v) {
    Val *n = val_new(BAG_I64);
    if (n != NULL) n->i = v;
    return n;
}

static Val *seg_f64(double v) {
    Val *n = val_new(BAG_F64);
    if (n != NULL) n->d = v;
    return n;
}

static Val *seg_str(const char *s) {
    Val *n = val_new(BAG_STR);
    if (n == NULL) return NULL;
    n->s = strdup(s);
    if (n->s == NULL) {
        val_free(n);
        return NULL;
    }
    return n;
}

static int seg_add(Val *parent, Val *child) {
    Val **next;
    if (parent == NULL || child == NULL) return -1;
    next = (Val **)realloc(parent->kids, (size_t)(parent->nkids + 1) * sizeof(Val *));
    if (next == NULL) return -1;
    parent->kids = next;
    parent->kids[parent->nkids++] = child;
    return 0;
}

static const int SEG_LEN[SEGMENT_ENTRIES] = {60, 7, 18, 20, 32, 32};
static const int SEG_OFF[SEGMENT_ENTRIES] = {0, 60, 67, 85, 105, 137};

static void put_le32(uint8_t *p, int32_t v) {
    uint32_t u = (uint32_t)v;
    p[0] = (uint8_t)u;
    p[1] = (uint8_t)(u >> 8);
    p[2] = (uint8_t)(u >> 16);
    p[3] = (uint8_t)(u >> 24);
}

static void put_le16(uint8_t *p, int16_t v) {
    uint16_t u = (uint16_t)v;
    p[0] = (uint8_t)u;
    p[1] = (uint8_t)(u >> 8);
}

static int32_t get_le32(const uint8_t *p) {
    return (int32_t)((uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24));
}

static int16_t get_le16(const uint8_t *p) {
    return (int16_t)(p[0] | (p[1] << 8));
}

static int finite_num(double v) { return v == v; }

static int32_t cm_of(double meters) {
    double c;
    if (!finite_num(meters)) return (int32_t)0x80000000;
    c = meters * 100.0;
    if (c >= 0) c += 0.5;
    else c -= 0.5;
    if (c > 2147483647.0 || c < -2147483647.0) return (int32_t)0x80000000;
    return (int32_t)c;
}

static int32_t cmu_of(double meters) {
    int32_t v;
    if (!finite_num(meters) || meters < 0) return -1;
    v = cm_of(meters);
    if (v < 0) return -1;
    return v;
}

static int32_t ll_of(double deg) {
    double c;
    if (!finite_num(deg)) return 2147483647;
    c = deg * 1e7;
    if (c >= 0) c += 0.5;
    else c -= 0.5;
    if (c > 1800000000.0 || c < -1800000000.0) return 2147483647;
    return (int32_t)c;
}

static int16_t cdeg_of(double deg) {
    double c;
    if (!finite_num(deg)) return (int16_t)0x8000;
    while (deg > 180.0) deg -= 360.0;
    while (deg < -180.0) deg += 360.0;
    c = deg * 100.0;
    if (c >= 0) c += 0.5;
    else c -= 0.5;
    if (c > 18000.0 || c < -18000.0) return (int16_t)0x8000;
    return (int16_t)c;
}

static int16_t cdegu_of(double deg) {
    double c;
    if (!finite_num(deg) || deg < 0) return (int16_t)0x8000;
    c = deg * 100.0 + 0.5;
    if (c > 18000.0) return (int16_t)0x8000;
    return (int16_t)c;
}

static int32_t dt_of(double ms) {
    if (!finite_num(ms)) return (int32_t)0x80000000;
    if (ms >= 0) ms += 0.5;
    else ms -= 0.5;
    if (ms > 2147483647.0 || ms < -2147483647.0) return (int32_t)0x80000000;
    return (int32_t)ms;
}

static void fill_unknown_entry(uint8_t *ent, int kind) {
    int i;
    memset(ent, 0, (size_t)SEG_LEN[kind]);
    if (kind == 0) {
        put_le32(ent + 0, 2147483647);
        put_le32(ent + 4, 2147483647);
        put_le32(ent + 8, (int32_t)0x80000000);
        for (i = 0; i < 4; i++) put_le32(ent + 12 + i * 4, -1);
        for (i = 0; i < 6; i++) put_le32(ent + 28 + i * 4, (int32_t)0x80000000);
        put_le32(ent + 52, -1);
        put_le32(ent + 56, (int32_t)0x80000000);
    } else if (kind == 1) {
        put_le16(ent + 0, (int16_t)0x8000);
        put_le16(ent + 2, (int16_t)0x8000);
        put_le16(ent + 4, (int16_t)0x8000);
        ent[6] = 0;
    } else if (kind == 2) {
        put_le32(ent + 0, (int32_t)0x80000000);
        put_le32(ent + 4, (int32_t)0x80000000);
        put_le16(ent + 8, 0);
        put_le32(ent + 10, -1);
        put_le32(ent + 14, -1);
    } else if (kind == 3) {
        put_le32(ent + 0, (int32_t)0x80000000);
        put_le32(ent + 4, (int32_t)0x80000000);
        put_le32(ent + 8, (int32_t)0x80000000);
        put_le16(ent + 12, (int16_t)0x8000);
        put_le16(ent + 14, (int16_t)0x8000);
        put_le32(ent + 16, -1);
    } else {
        put_le32(ent + 0, (int32_t)0x80000000);
        put_le32(ent + 4, (int32_t)0x80000000);
        put_le32(ent + 8, (int32_t)0x80000000);
        for (i = 0; i < 5; i++) put_le32(ent + 12 + i * 4, -1);
    }
}

static int put_cm_val(Val *row, const char *key, int32_t raw) {
    if (raw == (int32_t)0x80000000) return 0;
    return val_put(row, key, seg_f64((double)raw / 100.0));
}

static int put_cmu_val(Val *row, const char *key, int32_t raw) {
    if (raw < 0) return 0;
    return val_put(row, key, seg_f64((double)raw / 100.0));
}

static int put_ll_val(Val *row, const char *key, int32_t raw) {
    if (raw == 2147483647) return 0;
    return val_put(row, key, seg_f64((double)raw / 1e7));
}

static int put_cdeg_val(Val *row, const char *key, int16_t raw) {
    if (raw == (int16_t)0x8000) return 0;
    return val_put(row, key, seg_f64((double)raw / 100.0));
}

static int decode_entry(Val *list, const uint8_t *ent, int kind) {
    Val *row = val_new(BAG_MAP);
    const char *name = kind == 0 ? "gps" : kind == 1 ? "direction" : kind == 2 ? "steps" : kind == 3 ? "bridge" :
        kind == 4 ? "anchor" : "calculated";
    if (row == NULL) return -1;
    if (val_put(row, "kind", seg_str(name)) != 0) {
        val_free(row);
        return -1;
    }
    if (kind == 0) {
        if (put_ll_val(row, "lat", get_le32(ent)) != 0 || put_ll_val(row, "lon", get_le32(ent + 4)) != 0 ||
            put_cm_val(row, "alt", get_le32(ent + 8)) != 0 || put_cmu_val(row, "err_east", get_le32(ent + 12)) != 0 ||
            put_cmu_val(row, "err_north", get_le32(ent + 16)) != 0 || put_cmu_val(row, "err_up", get_le32(ent + 20)) != 0 ||
            put_cmu_val(row, "err_horizontal", get_le32(ent + 24)) != 0 ||
            put_cm_val(row, "shift_east", get_le32(ent + 28)) != 0 || put_cm_val(row, "shift_north", get_le32(ent + 32)) != 0 ||
            put_cm_val(row, "shift_up", get_le32(ent + 36)) != 0 || put_cm_val(row, "shift_err_east", get_le32(ent + 40)) != 0 ||
            put_cm_val(row, "shift_err_north", get_le32(ent + 44)) != 0 || put_cm_val(row, "shift_err_up", get_le32(ent + 48)) != 0 ||
            put_cmu_val(row, "projection_err", get_le32(ent + 52)) != 0) {
            val_free(row);
            return -1;
        }
        if (get_le32(ent + 56) != (int32_t)0x80000000 && val_put(row, "time", seg_i64(get_le32(ent + 56))) != 0) {
            val_free(row);
            return -1;
        }
    } else if (kind == 1) {
        if (put_cdeg_val(row, "err", get_le16(ent + 2)) != 0) {
            val_free(row);
            return -1;
        }
        if (get_le16(ent + 4) != (int16_t)0x8000 && val_put(row, "field_ut", seg_f64((double)get_le16(ent + 4))) != 0) {
            val_free(row);
            return -1;
        }
        if (ent[6] != 0 && val_put(row, "source", seg_i32(ent[6])) != 0) {
            val_free(row);
            return -1;
        }
        if (get_le16(ent) != (int16_t)0x8000) {
            double rad = (double)get_le16(ent) / 100.0 * 3.141592653589793 / 180.0;
            if (val_put(row, "heading", seg_f64(rad)) != 0 || val_put(row, "azimuth", seg_f64(rad)) != 0) {
                val_free(row);
                return -1;
            }
        }
    } else if (kind == 2) {
        int32_t sx = get_le32(ent);
        int32_t sy = get_le32(ent + 4);
        uint16_t flags = (uint16_t)get_le16(ent + 8);
        if (put_cm_val(row, "x", sx) != 0 || put_cm_val(row, "y", sy) != 0 ||
            put_cmu_val(row, "err", get_le32(ent + 10)) != 0 ||
            put_cmu_val(row, "projection_err", get_le32(ent + 14)) != 0) {
            val_free(row);
            return -1;
        }
        if ((flags != 0 || sx != (int32_t)0x80000000 || sy != (int32_t)0x80000000) &&
            val_put(row, "flags", seg_i32((int)flags)) != 0) {
            val_free(row);
            return -1;
        }
    } else if (kind == 3) {
        if (put_cm_val(row, "tx", get_le32(ent)) != 0 || put_cm_val(row, "ty", get_le32(ent + 4)) != 0 ||
            put_cm_val(row, "tz", get_le32(ent + 8)) != 0 || put_cdeg_val(row, "yaw", get_le16(ent + 12)) != 0 ||
            put_cdeg_val(row, "yaw_err", get_le16(ent + 14)) != 0 || put_cmu_val(row, "err", get_le32(ent + 16)) != 0) {
            val_free(row);
            return -1;
        }
    } else {
        if (put_cm_val(row, "x", get_le32(ent)) != 0 || put_cm_val(row, "y", get_le32(ent + 4)) != 0 ||
            put_cm_val(row, "z", get_le32(ent + 8)) != 0 || put_cmu_val(row, "err_east", get_le32(ent + 12)) != 0 ||
            put_cmu_val(row, "err_north", get_le32(ent + 16)) != 0 || put_cmu_val(row, "err_up", get_le32(ent + 20)) != 0 ||
            put_cmu_val(row, "err_horizontal", get_le32(ent + 24)) != 0 ||
            put_cmu_val(row, "projection_err", get_le32(ent + 28)) != 0) {
            val_free(row);
            return -1;
        }
    }
    if (seg_add(list, row) != 0) {
        val_free(row);
        return -1;
    }
    return 0;
}

static int decode_segment_val(const uint8_t *payload, int payload_len, Val **out) {
    Val *map = NULL;
    Val *list = NULL;
    uint32_t id;
    int e;
    if (payload == NULL || payload_len != SEGMENT_BYTES) return -1;
    id = ru32(payload);
    map = val_new(BAG_MAP);
    list = val_new(BAG_LIST);
    if (map == NULL || list == NULL) {
        val_free(map);
        val_free(list);
        return -1;
    }
    if (val_put(map, "v", seg_i32(1)) != 0 || val_put(map, "seq", seg_i32((int)id)) != 0 ||
        val_put(map, "device", seg_str("")) != 0 || val_put(map, "run", seg_str("")) != 0 ||
        val_put(map, "level", seg_str("")) != 0 || val_put(map, "utc_ms", seg_i64(0)) != 0 ||
        val_put(map, "mono_us", seg_i64(0)) != 0 || val_put(map, "segment_id", seg_i32((int)id)) != 0 ||
        val_put(map, "type", seg_str("segment")) != 0 ||
        val_put(map, "block_bytes", seg_i32(SEGMENT_BYTES)) != 0) {
        val_free(map);
        val_free(list);
        return -1;
    }
    for (e = 0; e < SEGMENT_ENTRIES; e++) {
        if (decode_entry(list, payload + 4 + SEG_OFF[e], e) != 0) {
            val_free(map);
            val_free(list);
            return -1;
        }
    }
    if (val_put(map, "entries", list) != 0) {
        val_free(list);
        val_free(map);
        return -1;
    }
    *out = map;
    return 0;
}

static int emit_segment(Buf *bags, const uint8_t *frame, int frame_len, int *count) {
    int type = 0;
    const uint8_t *payload = NULL;
    int payload_len = 0;
    Val *map = NULL;
    Buf bag;
    if (walk_check_frame(frame, (size_t)frame_len, &type, &payload, &payload_len) != 0) return 0;
    if (type != SEGMENT_CODE || payload == NULL || payload_len != SEGMENT_BYTES) return 0;
    if (decode_segment_val(payload, payload_len, &map) != 0 || map == NULL) return -1;
    buf_init(&bag);
    if (val_to_bag(map, &bag) != 0 || put_named_bag(bags, "segment", bag.p, bag.n) != 0) {
        buf_free(&bag);
        val_free(map);
        return -1;
    }
    buf_free(&bag);
    val_free(map);
    *count += 1;
    return 0;
}

static uint8_t *find_segment(Walk *w, uint32_t segment_id) {
    uint8_t *base = (uint8_t *)w->base;
    uint64_t cursor = records_begin(w->schema);
    uint64_t limit = w->end;
    while (cursor + 6 <= limit) {
        uint32_t length = ru32(base + cursor);
        uint64_t frame = 6ull + (uint64_t)length;
        int type;
        if (frame < 6 || cursor + frame > limit) break;
        type = base[cursor + 4] | (base[cursor + 5] << 8);
        if (type == SEGMENT_CODE && length == (uint32_t)SEGMENT_BYTES && ru32(base + cursor + 6) == segment_id) {
            return base + cursor;
        }
        cursor += frame;
    }
    return NULL;
}

static int write_segment_frame(Walk *w, uint32_t segment_id) {
    uint32_t payload_len = (uint32_t)SEGMENT_BYTES;
    uint32_t frame_len = payload_len + 6u;
    uint8_t *frame;
    int rc;
    if (w->end > w->reserve || (uint64_t)frame_len > w->reserve - w->end) return WALK_FULL;
    rc = ensure_mapped(w, w->end + frame_len, frame_len);
    if (rc != WALK_OK) return rc;
    frame = (uint8_t *)w->base + w->end;
    memset(frame, 0, frame_len);
    wu32(frame, payload_len);
    frame[4] = (uint8_t)SEGMENT_CODE;
    frame[5] = (uint8_t)(SEGMENT_CODE >> 8);
    wu32(frame + 6, segment_id);
    {
        int e;
        for (e = 0; e < SEGMENT_ENTRIES; e++) fill_unknown_entry(frame + 6 + 4 + SEG_OFF[e], e);
    }
    __sync_synchronize();
    publish(w, w->end + frame_len);
    note_rate(w, frame_len);
    if ((uint64_t)frame_len > w->largest_record) w->largest_record = frame_len;
    return WALK_OK;
}

int walk_range_blank_bytes(void) { return RANGE_SLOT_BYTES; }

int walk_segment_bytes(void) { return SEGMENT_BYTES; }

/* NaN is unknown. A stored 0 is a real zero. */
static void pack_entry(uint8_t *ent, int entry, const double *f) {
    fill_unknown_entry(ent, entry);
    if (entry == 0) {
        put_le32(ent + 0, ll_of(f[0]));
        put_le32(ent + 4, ll_of(f[1]));
        put_le32(ent + 8, cm_of(f[2]));
        put_le32(ent + 12, cmu_of(f[3]));
        put_le32(ent + 16, cmu_of(f[4]));
        put_le32(ent + 20, cmu_of(f[5]));
        put_le32(ent + 24, cmu_of(f[6]));
        put_le32(ent + 28, cm_of(f[7]));
        put_le32(ent + 32, cm_of(f[8]));
        put_le32(ent + 36, cm_of(f[9]));
        put_le32(ent + 40, cm_of(f[10]));
        put_le32(ent + 44, cm_of(f[11]));
        put_le32(ent + 48, cm_of(f[12]));
        put_le32(ent + 52, cmu_of(f[13]));
        put_le32(ent + 56, dt_of(f[14]));
    } else if (entry == 1) {
        put_le16(ent + 0, cdeg_of(f[0]));
        put_le16(ent + 2, cdegu_of(f[1]));
        if (finite_num(f[2])) put_le16(ent + 4, (int16_t)(f[2] >= 0 ? f[2] + 0.5 : f[2] - 0.5));
        if (finite_num(f[3]) && f[3] >= 0 && f[3] <= 255) ent[6] = (uint8_t)(f[3] + 0.5);
    } else if (entry == 2) {
        put_le32(ent + 0, cm_of(f[0]));
        put_le32(ent + 4, cm_of(f[1]));
        if (finite_num(f[2]) && f[2] >= 0 && f[2] <= 65535) put_le16(ent + 8, (int16_t)(uint16_t)(f[2] + 0.5));
        put_le32(ent + 10, cmu_of(f[3]));
        put_le32(ent + 14, cmu_of(f[4]));
    } else if (entry == 3) {
        /* Bridge stays unknown. */
    } else {
        put_le32(ent + 0, cm_of(f[0]));
        put_le32(ent + 4, cm_of(f[1]));
        put_le32(ent + 8, cm_of(f[2]));
        put_le32(ent + 12, cmu_of(f[3]));
        put_le32(ent + 16, cmu_of(f[4]));
        put_le32(ent + 20, cmu_of(f[5]));
        put_le32(ent + 24, cmu_of(f[6]));
        put_le32(ent + 28, cmu_of(f[7]));
    }
}

int walk_update_segment_packed(Walk *w, uint32_t segment_id, int entry, const double *fields, int n) {
    uint8_t ent[60];
    if (fields == NULL || n != SEG_PACKED || entry < 0 || entry >= SEGMENT_ENTRIES) return WALK_ENCODE;
    pack_entry(ent, entry, fields);
    return walk_update_segment(w, segment_id, entry, ent, SEG_LEN[entry]);
}

int walk_reserve_segment(Walk *w, uint32_t segment_id) {
    int rc;
    if (w == NULL) return WALK_ENCODE;
    pthread_mutex_lock(&w->lock);
    if (find_segment(w, segment_id) != NULL) {
        pthread_mutex_unlock(&w->lock);
        return WALK_OK;
    }
    rc = write_segment_frame(w, segment_id);
    pthread_mutex_unlock(&w->lock);
    return rc;
}

int walk_update_segment(Walk *w, uint32_t segment_id, int entry, const uint8_t *fixed_entry, int entry_len) {
    uint8_t *frame;
    if (w == NULL || fixed_entry == NULL || entry < 0 || entry >= SEGMENT_ENTRIES || entry_len != SEG_LEN[entry]) {
        return WALK_ENCODE;
    }
    pthread_mutex_lock(&w->lock);
    frame = find_segment(w, segment_id);
    if (frame == NULL) {
        int rc = write_segment_frame(w, segment_id);
        if (rc != WALK_OK) {
            pthread_mutex_unlock(&w->lock);
            return rc;
        }
        frame = find_segment(w, segment_id);
    }
    if (frame == NULL) {
        pthread_mutex_unlock(&w->lock);
        return WALK_ENCODE;
    }
    memcpy(frame + 6 + 4 + SEG_OFF[entry], fixed_entry, (size_t)SEG_LEN[entry]);
    __sync_synchronize();
    pthread_mutex_unlock(&w->lock);
    return WALK_OK;
}

static int fixed_field_size(const Field *f) {
    const char *t;
    int i, total;
    if (f == NULL || f->type == NULL) return -1;
    t = f->type;
    if (strcmp(t, "u8") == 0 || strcmp(t, "i8") == 0 || strcmp(t, "rssi") == 0) return 1;
    if (strcmp(t, "u16") == 0 || strcmp(t, "i16") == 0 || strcmp(t, "cdeg") == 0 || strcmp(t, "cdegu") == 0 ||
        strcmp(t, "ut") == 0 || strcmp(t, "off") == 0 || strcmp(t, "u16u") == 0 || strcmp(t, "cdb") == 0 ||
        strcmp(t, "cms16") == 0 || strcmp(t, "milli") == 0 || strcmp(t, "centi") == 0 || strcmp(t, "b2") == 0) {
        return 2;
    }
    if (strcmp(t, "u32") == 0 || strcmp(t, "i32") == 0 || strcmp(t, "f32") == 0 || strcmp(t, "ll") == 0 ||
        strcmp(t, "cm") == 0 || strcmp(t, "cmu") == 0 || strcmp(t, "q") == 0 || strcmp(t, "hpa") == 0 ||
        strcmp(t, "dt") == 0 || strcmp(t, "mmu") == 0 || strcmp(t, "hz") == 0 || strcmp(t, "cms") == 0 ||
        strcmp(t, "sec") == 0) {
        return 4;
    }
    if (strcmp(t, "mac") == 0) return 6;
    if (strcmp(t, "u64") == 0 || strcmp(t, "i64") == 0 || strcmp(t, "f64") == 0 || strcmp(t, "ms") == 0 ||
        strcmp(t, "ns") == 0 || strcmp(t, "ps") == 0 || strcmp(t, "cm64") == 0 || strcmp(t, "mm64") == 0 ||
        strcmp(t, "b8") == 0) {
        return 8;
    }
    if (strcmp(t, "ssid32") == 0) return 33;
    if (strcmp(t, "object") == 0) {
        total = 0;
        for (i = 0; i < f->nkids; i++) {
            int k = fixed_field_size(&f->kids[i]);
            if (k < 0) return -1;
            total += k;
        }
        return total;
    }
    return -1;
}

static void init_scan_layout(Walk *w) {
    const Rec *scan;
    int i, off = 0;
    w->scan_calc_off = -1;
    w->scan_bssids_off = -1;
    w->scan_bssid_stride = -1;
    w->scan_bssid_rtt_off = -1;
    w->scan_bssid_uwb_off = -1;
    if (w == NULL || w->schema == NULL) return;
    scan = schema_find(w->schema, "scan");
    if (scan == NULL || !scan->fixed) return;
    for (i = 0; i < scan->nfields; i++) {
        const Field *f = &scan->fields[i];
        int sz;
        if (strcmp(f->name, "calculated") == 0 && strcmp(f->type, "object") == 0) {
            sz = fixed_field_size(f);
            if (sz == 28) w->scan_calc_off = off;
        }
        if (strcmp(f->name, "bssids") == 0 && strcmp(f->type, "list") == 0 && strcmp(f->unit, "object") == 0) {
            int k, boff = 0, stride_ok = 1;
            w->scan_bssids_off = off;
            for (k = 0; k < f->nkids; k++) {
                int ksz = fixed_field_size(&f->kids[k]);
                if (ksz < 0) {
                    stride_ok = 0;
                    break;
                }
                if (strcmp(f->kids[k].name, "rtt") == 0 && ksz == 15) w->scan_bssid_rtt_off = boff;
                if (strcmp(f->kids[k].name, "uwb") == 0 && ksz == 16) w->scan_bssid_uwb_off = boff;
                boff += ksz;
            }
            if (stride_ok) w->scan_bssid_stride = boff;
            break;
        }
        sz = fixed_field_size(f);
        if (sz < 0) break;
        off += sz;
    }
}

static void record_scan_slot(Walk *w, int32_t seq, uint64_t payload_off, uint32_t payload_len) {
    uint32_t count = 0;
    if (w->scan_calc_off < 0 && w->scan_bssids_off < 0) return;
    if (w->scan_bssids_off >= 0 && payload_len >= (uint32_t)w->scan_bssids_off + 4u) {
        count = ru32((const uint8_t *)w->base + payload_off + (uint64_t)w->scan_bssids_off);
    }
    if (w->nscans == w->cscans) {
        int cap = w->cscans == 0 ? 32 : w->cscans * 2;
        ScanSlot *next = (ScanSlot *)realloc(w->scans, (size_t)cap * sizeof(ScanSlot));
        if (next == NULL) return;
        w->scans = next;
        w->cscans = cap;
    }
    w->scans[w->nscans].seq = seq;
    w->scans[w->nscans].payload_off = payload_off;
    w->scans[w->nscans].fixed_ptr = (uint8_t *)w->base + payload_off;
    w->scans[w->nscans].payload_len = payload_len;
    w->scans[w->nscans].bssid_count = count;
    w->nscans++;
}

static ScanSlot *find_scan_slot(Walk *w, int32_t seq) {
    int i;
    for (i = w->nscans - 1; i >= 0; i--) {
        if (w->scans[i].seq == seq) return &w->scans[i];
    }
    return NULL;
}

uint8_t *walk_scan_fixed_ptr(Walk *w, int32_t seq, uint64_t *offset_out) {
    ScanSlot *slot;
    uint8_t *ptr = NULL;
    if (w == NULL) return NULL;
    pthread_mutex_lock(&w->lock);
    slot = find_scan_slot(w, seq);
    if (slot != NULL) {
        ptr = slot->fixed_ptr;
        if (offset_out != NULL) *offset_out = slot->payload_off;
    }
    pthread_mutex_unlock(&w->lock);
    return ptr;
}

int walk_scan_backfill_calculated(Walk *w, int32_t seq, const double *fields, int n) {
    ScanSlot *slot;
    uint8_t *dst;
    if (w == NULL || fields == NULL || n != 7) return WALK_ENCODE;
    pthread_mutex_lock(&w->lock);
    if (w->scan_calc_off < 0) {
        pthread_mutex_unlock(&w->lock);
        return WALK_ENCODE;
    }
    slot = find_scan_slot(w, seq);
    if (slot == NULL || (uint32_t)w->scan_calc_off + 28u > slot->payload_len ||
        slot->payload_off + (uint64_t)w->scan_calc_off + 28ull > w->mapped) {
        pthread_mutex_unlock(&w->lock);
        return WALK_ENCODE;
    }
    dst = slot->fixed_ptr + w->scan_calc_off;
    put_le32(dst + 0, cm_of(fields[0]));
    put_le32(dst + 4, cm_of(fields[1]));
    put_le32(dst + 8, cm_of(fields[2]));
    put_le32(dst + 12, cmu_of(fields[3]));
    put_le32(dst + 16, cmu_of(fields[4]));
    put_le32(dst + 20, cmu_of(fields[5]));
    put_le32(dst + 24, cmu_of(fields[6]));
    __sync_synchronize();
    pthread_mutex_unlock(&w->lock);
    return WALK_OK;
}

int walk_scan_backfill_bssid_rtt(
    Walk *w, int32_t seq, const uint8_t mac[6],
    int status, double distance_m, double stddev_m, int attempts, int successes, int mc, int az) {
    ScanSlot *slot;
    uint32_t i;
    if (w == NULL || mac == NULL) return WALK_ENCODE;
    pthread_mutex_lock(&w->lock);
    if (w->scan_bssids_off < 0 || w->scan_bssid_stride <= 0 || w->scan_bssid_rtt_off < 0) {
        pthread_mutex_unlock(&w->lock);
        return WALK_ENCODE;
    }
    slot = find_scan_slot(w, seq);
    if (slot == NULL) {
        pthread_mutex_unlock(&w->lock);
        return WALK_ENCODE;
    }
    for (i = 0; i < slot->bssid_count; i++) {
        uint64_t rel = (uint64_t)w->scan_bssids_off + 4ull + (uint64_t)i * (uint64_t)w->scan_bssid_stride;
        uint8_t *entry;
        uint8_t *rtt;
        if (rel + (uint64_t)w->scan_bssid_stride > (uint64_t)slot->payload_len) break;
        if (slot->payload_off + rel + (uint64_t)w->scan_bssid_stride > w->mapped) break;
        entry = slot->fixed_ptr + rel;
        if (memcmp(entry, mac, 6) != 0) continue;
        rtt = entry + w->scan_bssid_rtt_off;
        rtt[0] = (uint8_t)(status & 0xff);
        put_le32(rtt + 1, cmu_of(distance_m));
        put_le32(rtt + 5, cmu_of(stddev_m));
        put_le16(rtt + 9, (int16_t)(uint16_t)(attempts < 0 || attempts > 65534 ? 65535 : attempts));
        put_le16(rtt + 11, (int16_t)(uint16_t)(successes < 0 || successes > 65534 ? 65535 : successes));
        rtt[13] = (uint8_t)(mc ? 1 : 0);
        rtt[14] = (uint8_t)(az ? 1 : 0);
        __sync_synchronize();
        pthread_mutex_unlock(&w->lock);
        return WALK_OK;
    }
    pthread_mutex_unlock(&w->lock);
    return WALK_ENCODE;
}

int walk_scan_backfill_bssid_uwb(Walk *w, int32_t seq, const uint8_t mac[6], const double *fields, int n) {
    ScanSlot *slot;
    uint32_t i;
    if (w == NULL || mac == NULL || fields == NULL || n != 6) return WALK_ENCODE;
    pthread_mutex_lock(&w->lock);
    if (w->scan_bssids_off < 0 || w->scan_bssid_stride <= 0 || w->scan_bssid_uwb_off < 0) {
        pthread_mutex_unlock(&w->lock);
        return WALK_ENCODE;
    }
    slot = find_scan_slot(w, seq);
    if (slot == NULL) {
        pthread_mutex_unlock(&w->lock);
        return WALK_ENCODE;
    }
    for (i = 0; i < slot->bssid_count; i++) {
        uint64_t rel = (uint64_t)w->scan_bssids_off + 4ull + (uint64_t)i * (uint64_t)w->scan_bssid_stride;
        uint8_t *entry;
        uint8_t *uwb;
        if (rel + (uint64_t)w->scan_bssid_stride > (uint64_t)slot->payload_len) break;
        if (slot->payload_off + rel + (uint64_t)w->scan_bssid_stride > w->mapped) break;
        entry = slot->fixed_ptr + rel;
        if (memcmp(entry, mac, 6) != 0) continue;
        uwb = entry + w->scan_bssid_uwb_off;
        put_le32(uwb + 0, cmu_of(fields[0]));
        put_le32(uwb + 4, cmu_of(fields[1]));
        put_le16(uwb + 8, cdeg_of(fields[2]));
        put_le16(uwb + 10, cdeg_of(fields[3]));
        put_le16(uwb + 12, cdegu_of(fields[4]));
        put_le16(uwb + 14, cdegu_of(fields[5]));
        __sync_synchronize();
        pthread_mutex_unlock(&w->lock);
        return WALK_OK;
    }
    pthread_mutex_unlock(&w->lock);
    return WALK_ENCODE;
}

static void update_ctx(char *dev, int dcap, char *run, int rcap, char *lvl, int lcap, int64_t *t0_ms, const char *rec_name, const Val *val) {
    if (strcmp(rec_name, "run") == 0) {
        const char *d = vstr(val_map_get(val, "device"));
        const char *r = vstr(val_map_get(val, "run"));
        const char *l = vstr(val_map_get(val, "level"));
        const Val *t0 = val_map_get(val, "t0");
        if (d[0] != 0) copy_cap(dev, dcap, d);
        if (r[0] != 0) copy_cap(run, rcap, r);
        if (l[0] != 0) copy_cap(lvl, lcap, l);
        if (t0 != NULL) *t0_ms = vi64(t0);
    } else if (strcmp(rec_name, "level") == 0) {
        const char *d = vstr(val_map_get(val, "device"));
        const char *r = vstr(val_map_get(val, "run"));
        const char *l = vstr(val_map_get(val, "level"));
        if (d[0] != 0) copy_cap(dev, dcap, d);
        if (r[0] != 0) copy_cap(run, rcap, r);
        if (l[0] != 0) copy_cap(lvl, lcap, l);
    }
}

static void update_gps_ctx(WalkRead *into, const char *rec_name, const Val *val, const char *cur_level) {
    const char *level;
    double lat;
    double lon;
    const Val *ola;
    const Val *olo;
    if (into == NULL || val == NULL) return;
    if (strcmp(rec_name, "level") == 0) {
        level = vstr(val_map_get(val, "level"));
        if (level[0] == 0) level = cur_level;
        ola = val_map_get(val, "gps_origin_lat");
        olo = val_map_get(val, "gps_origin_lon");
        if (level[0] != 0 && ola != NULL && olo != NULL) {
            note_level_gps_origin(into, level, vf64(ola), vf64(olo));
        }
        return;
    }
    if (strcmp(rec_name, "gps") == 0 || strcmp(rec_name, "position") == 0 || strcmp(rec_name, "scan") == 0) {
        level = vstr(val_map_get(val, "level"));
        if (level[0] == 0) level = cur_level;
        if (level[0] == 0) return;
        if (!scan_gps_latlon(val, &lat, &lon)) return;
        note_level_first_fix(into, level, lat, lon);
    }
}

static int walk_records_until(const Schema *schema, const uint8_t *base, uint64_t limit, uint64_t *good_end, Buf *bags, WalkRead *into, Walk *track_scans) {
    uint64_t cursor = records_begin(schema);
    int count = 0;
    Buf local;
    int own = bags == NULL;
    if (own) buf_init(&local);
    else local = *bags;
    if (put_count_records(&local, 0) != 0) return WALK_ENCODE;
    while (cursor + 6 <= limit) {
        int type = 0;
        const uint8_t *payload = NULL;
        int payload_len = 0;
        uint32_t length = ru32(base + cursor);
        uint64_t frame = 6ull + (uint64_t)length;
        const Rec *rec;
        Val *val = NULL;
        Buf bag;
        if (frame < 6 || cursor + frame > limit) break;
        type = (int)(base[cursor + 4] | ((uint16_t)base[cursor + 5] << 8));
        if (type == 30) {
            if (!own) {
                if (emit_reserved_slot(&local, base + cursor, (int)frame, &count) != 0) {
                    if (own) buf_free(&local);
                    return WALK_ENCODE;
                }
            }
            cursor += frame;
            continue;
        }
        if (type == SEGMENT_CODE) {
            if (!own) {
                if (emit_segment(&local, base + cursor, (int)frame, &count) != 0) {
                    if (own) buf_free(&local);
                    return WALK_ENCODE;
                }
            }
            cursor += frame;
            continue;
        }
        if (walk_check_frame(base + cursor, (size_t)frame, &type, &payload, &payload_len) != 0) break;
        rec = schema_code(schema, type);
        if (rec == NULL) {
            cursor += frame;
            continue;
        }
        if (walk_decode_record(rec, payload, payload_len, &val) != 0 || val == NULL) {
            val_free(val);
            decode_failures++;
            cursor += frame;
            continue;
        }
        if (track_scans != NULL) {
            update_ctx(track_scans->cur_device, (int)sizeof(track_scans->cur_device),
                track_scans->cur_run, (int)sizeof(track_scans->cur_run),
                track_scans->cur_level, (int)sizeof(track_scans->cur_level),
                &track_scans->t0_ms, rec->name, val);
            if (strcmp(rec->name, "scan") == 0 && rec->fixed) {
                record_scan_slot(track_scans, (int32_t)vint(val_map_get(val, "seq"), 0), cursor + 6ull, (uint32_t)payload_len);
            }
        }
        if (into != NULL) {
            int seq = vint(val_map_get(val, "seq"), 0);
            if (seq > into->max_seq) into->max_seq = seq;
            update_ctx(into->cur_device, (int)sizeof(into->cur_device),
                into->cur_run, (int)sizeof(into->cur_run),
                into->cur_level, (int)sizeof(into->cur_level),
                &into->t0_ms, rec->name, val);
            if (strcmp(rec->name, "scan") == 0) {
                if (capture_scan(into, val) != 0) {
                    val_free(val);
                    if (own) buf_free(&local);
                    return WALK_IO;
                }
            }
            update_gps_ctx(into, rec->name, val, into->cur_level);
        }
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
    ok1 = slot_ok(base + slot_at + 12, &end1, &gen1);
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
    if (walk_records_until(w->schema, base, published, &good, NULL, NULL, w) != WALK_OK) return WALK_IO;
    w->end = good;
    w->generation = gen;
    w->active_slot = slot;
    if (good != published) {
        uint64_t trunc = page_round(good);
        if (trunc > w->reserve) return WALK_FULL;
        if (ftruncate(w->fd, (off_t)trunc) != 0) return WALK_IO;
        if (w->mapped > trunc) {
            if (mprotect((uint8_t *)w->base + trunc, (size_t)(w->mapped - trunc), PROT_NONE) != 0) return WALK_IO;
            w->mapped = trunc;
        }
        publish(w, good);
    }
    return WALK_OK;
}

static int release_fd(int fd, void *base, uint64_t bytes, int rc) {
    if (fd >= 0) close(fd);
    if (base != NULL && bytes != 0) munmap(base, (size_t)bytes);
    return rc;
}

static int open_on_fd(Walk **out, int fd, const char *header, uint64_t reserve) {
    Walk *w;
    struct stat st;
    uint64_t bytes;
    void *base;
    size_t header_len;
    if (fd < 0) return WALK_IO;
    if (header == NULL || out == NULL) return release_fd(fd, NULL, 0, WALK_ENCODE);
    header_len = strlen(header);
    if (header_len < 12) return release_fd(fd, NULL, 0, WALK_ENCODE);
    if (strncmp(header, "WALK 2\n", 7) != 0) return release_fd(fd, NULL, 0, WALK_ENCODE);
    if (strstr(header, "END-HEADER\n") == NULL) return release_fd(fd, NULL, 0, WALK_ENCODE);
    bytes = choose_reserve(reserve);
    if (bytes < header_len + 24) return release_fd(fd, NULL, 0, WALK_IO);
    base = reserve_map(bytes);
    if (base == NULL) return release_fd(fd, NULL, 0, WALK_IO);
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
    w->scan_calc_off = -1;
    w->scan_bssids_off = -1;
    w->scan_bssid_stride = -1;
    w->scan_bssid_rtt_off = -1;
    w->scan_bssid_uwb_off = -1;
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
        init_scan_layout(w);
        rc = map_initial(w, (uint64_t)schema->text_len + 24ull);
        if (rc != WALK_OK) {
            walk_close(w);
            return rc;
        }
        memcpy(w->base, schema->text, schema->text_len);
        memset((uint8_t *)w->base + schema->text_len, 0, 24);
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
        init_scan_layout(w);
        if (map_initial(w, (uint64_t)st.st_size > records_begin(w->schema) ? (uint64_t)st.st_size : records_begin(w->schema)) != WALK_OK) {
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

int walk_open_fd(Walk **out, int fd, const char *header, uint64_t reserve) {
    return open_on_fd(out, fd, header, reserve);
}

int walk_open(Walk **out, const char *path, const char *header, uint64_t reserve) {
    int fd;
    if (path == NULL) return WALK_ENCODE;
    fd = open(path, O_RDWR | O_CREAT, 0660);
    if (fd < 0) return WALK_IO;
    return open_on_fd(out, fd, header, reserve);
}

int walk_append_bag(Walk *w, const char *type, const uint8_t *bag, int bag_len) {
    const Rec *rec;
    Val *val = NULL;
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
    buf_reset(&w->scratch_payload);
    buf_reset(&w->scratch_frame);
    if (walk_encode_record(rec, val, &w->scratch_payload) != 0 ||
        walk_frame(rec->code, w->scratch_payload.p, w->scratch_payload.n, &w->scratch_frame) != 0) {
        val_free(val);
        pthread_mutex_unlock(&w->lock);
        return WALK_ENCODE;
    }
    if ((uint64_t)w->scratch_frame.n > (uint64_t)CHUNK_CAP) {
        val_free(val);
        pthread_mutex_unlock(&w->lock);
        return WALK_FULL;
    }
    if (w->end > w->reserve || (uint64_t)w->scratch_frame.n > w->reserve - w->end) {
        val_free(val);
        pthread_mutex_unlock(&w->lock);
        return WALK_FULL;
    }
    if ((uint64_t)w->scratch_frame.n > w->largest_record) w->largest_record = (uint64_t)w->scratch_frame.n;
    rc = ensure_mapped(w, w->end + (uint64_t)w->scratch_frame.n, (uint64_t)w->scratch_frame.n);
    if (rc != WALK_OK) {
        val_free(val);
        pthread_mutex_unlock(&w->lock);
        return rc;
    }
    {
        uint64_t frame_off = w->end;
        memcpy((uint8_t *)w->base + frame_off, w->scratch_frame.p, (size_t)w->scratch_frame.n);
        __sync_synchronize();
        publish(w, frame_off + (uint64_t)w->scratch_frame.n);
        note_rate(w, (uint64_t)w->scratch_frame.n);
        update_ctx(w->cur_device, (int)sizeof(w->cur_device), w->cur_run, (int)sizeof(w->cur_run),
            w->cur_level, (int)sizeof(w->cur_level), &w->t0_ms, type, val);
        if (strcmp(type, "scan") == 0) {
            if (rec->fixed) {
                record_scan_slot(w, (int32_t)vint(val_map_get(val, "seq"), 0), frame_off + 6ull, (uint32_t)w->scratch_payload.n);
            }
            note_live_scan(w, val);
        }
    }
    val_free(val);
    pthread_mutex_unlock(&w->lock);
    return WALK_OK;
}

static int load_slot(const uint8_t *slot, uint64_t *end, uint32_t *gen) {
    uint32_t g1;
    uint32_t g2;
    uint64_t value;
    g1 = ru32(slot + 8);
    __atomic_thread_fence(__ATOMIC_ACQUIRE);
    value = ru64(slot);
    __atomic_thread_fence(__ATOMIC_ACQUIRE);
    g2 = ru32(slot + 8);
    if (g1 != g2 || g1 == 0) return 0;
    *end = value;
    *gen = g1;
    return 1;
}

static uint64_t load_published(const Walk *w) {
    const uint8_t *base = (const uint8_t *)w->base;
    uint64_t at = (uint64_t)w->schema->text_len;
    uint64_t end0 = 0, end1 = 0, end = records_begin(w->schema);
    uint32_t gen0 = 0, gen1 = 0;
    int ok0 = load_slot(base + at, &end0, &gen0);
    int ok1 = load_slot(base + at + 12, &end1, &gen1);
    if (ok0 && (!ok1 || gen0 >= gen1)) end = end0;
    else if (ok1) end = end1;
    if (end > w->reserve) end = w->reserve;
    return end;
}

int walk_records(Walk *w, uint8_t **out, int *out_len) {
    Buf bags;
    uint64_t good = 0;
    uint64_t end;
    size_t n;
    if (w == NULL || out == NULL || out_len == NULL) return WALK_IO;
    end = load_published(w);
    buf_init(&bags);
    if (walk_records_until(w->schema, (uint8_t *)w->base, end, &good, &bags, NULL, NULL) != WALK_OK) {
        buf_free(&bags);
        return WALK_ENCODE;
    }
    n = bags.n < 0 ? 0 : (size_t)bags.n;
    if (walk_jni_len(n) != WALK_OK) {
        buf_free(&bags);
        return WALK_ENCODE;
    }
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
    PoseChunk *chunk;
    if (w == NULL) return;
    if (w->base != NULL && w->reserve != 0) munmap(w->base, (size_t)w->reserve);
    if (w->fd >= 0) close(w->fd);
    schema_free(w->schema);
    chunk = w->live_head;
    while (chunk != NULL) {
        PoseChunk *next = chunk->next;
        free(chunk);
        chunk = next;
    }
    buf_free(&w->scratch_payload);
    buf_free(&w->scratch_frame);
    free(w->scans);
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
    if (slot_at + 24 > len) return -1;
    ok0 = slot_ok(base + slot_at, &end0, &gen0);
    ok1 = slot_ok(base + slot_at + 12, &end1, &gen1);
    if (!ok0 && !ok1) return -1;
    if (ok0 && (!ok1 || gen0 >= gen1)) *end = end0;
    else *end = end1;
    if (*end > len) *end = len;
    (void)schema;
    return hend;
}

int walk_read_open_fd(WalkRead **out, int fd) {
    struct stat st;
    void *map;
    int hend;
    WalkRead *r;
    if (fd < 0 || out == NULL) {
        if (fd >= 0) close(fd);
        return WALK_IO;
    }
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

int walk_read_open(WalkRead **out, const char *path) {
    int fd;
    if (path == NULL) return WALK_IO;
    fd = open(path, O_RDONLY);
    if (fd < 0) return WALK_IO;
    return walk_read_open_fd(out, fd);
}

int walk_read_bags(WalkRead *r, uint8_t **out, int *out_len) {
    Buf bags;
    uint64_t good = 0;
    if (r == NULL) return WALK_IO;
    buf_init(&bags);
    if (walk_records_until(r->schema, (uint8_t *)r->map, r->end, &good, &bags, NULL, NULL) != WALK_OK) {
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
    free(r->poses);
    free(r->gps_lvls);
    free(r->index_blob);
    free(r);
}

static int walk_map_prepare(WalkRead *r) {
    Buf bags;
    uint64_t good = 0;
    if (r == NULL) return WALK_IO;
    if (r->indexed) return WALK_OK;
    buf_init(&bags);
    if (walk_records_until(r->schema, (uint8_t *)r->map, r->end, &good, &bags, r, NULL) != WALK_OK) {
        buf_free(&bags);
        return WALK_ENCODE;
    }
    r->index_blob = bags.p;
    r->index_len = bags.n;
    r->indexed = 1;
    return WALK_OK;
}

int walk_map_index(WalkRead *r, uint8_t **out, int *out_len) {
    uint8_t *copy;
    int n;
    if (r == NULL || out == NULL || out_len == NULL) return WALK_ENCODE;
    if (walk_map_prepare(r) != WALK_OK) return WALK_ENCODE;
    n = r->index_len;
    copy = (uint8_t *)malloc(n > 0 ? (size_t)n : 1);
    if (copy == NULL) return WALK_IO;
    if (n > 0) memcpy(copy, r->index_blob, (size_t)n);
    *out = copy;
    *out_len = n;
    return WALK_OK;
}

int walk_map_scan_count(WalkRead *r) {
    if (r == NULL || walk_map_prepare(r) != WALK_OK) return 0;
    return r->scan_n;
}

int walk_map_max_seq(WalkRead *r) {
    if (r == NULL || walk_map_prepare(r) != WALK_OK) return 0;
    return r->max_seq;
}

int walk_map_poses(WalkRead *r, int limit, uint8_t **out, int *out_len) {
    Buf bags;
    int i, count = 0;
    if (r == NULL || out == NULL || out_len == NULL) return WALK_ENCODE;
    if (walk_map_prepare(r) != WALK_OK) return WALK_ENCODE;
    for (i = 0; i < r->nposes; i++) {
        if (limit < 0 || r->poses[i].scan_i < limit) count++;
    }
    buf_init(&bags);
    if (buf_u32(&bags, (uint32_t)count) != 0) {
        buf_free(&bags);
        return WALK_IO;
    }
    for (i = 0; i < r->nposes; i++) {
        MapPose *row = &r->poses[i];
        if (limit >= 0 && row->scan_i >= limit) continue;
        if (buf_u32(&bags, (uint32_t)row->seq) != 0 || buf_u32(&bags, (uint32_t)row->scan_i) != 0 ||
            buf_i64(&bags, row->utc_ms) != 0 || buf_f64(&bags, row->x) != 0 || buf_f64(&bags, row->y) != 0 ||
            buf_u32(&bags, (uint32_t)row->rssi) != 0 || buf_u32(&bags, (uint32_t)row->freq) != 0 ||
            buf_u8(&bags, row->width) != 0 || buf_u8(&bags, row->gen) != 0 ||
            buf_u8(&bags, (unsigned)row->unplaced) != 0 ||
            put_zstr(&bags, row->frame) != 0 || put_zstr(&bags, row->level) != 0 || put_zstr(&bags, row->run) != 0 ||
            put_zstr(&bags, row->bssid) != 0 || put_zstr(&bags, row->ssid) != 0) {
            buf_free(&bags);
            return WALK_IO;
        }
    }
    *out = bags.p;
    *out_len = bags.n;
    return WALK_OK;
}

static int write_pose(Buf *bags, const MapPose *row) {
    if (buf_u32(bags, (uint32_t)row->seq) != 0 || buf_u32(bags, (uint32_t)row->scan_i) != 0 ||
        buf_i64(bags, row->utc_ms) != 0 || buf_f64(bags, row->x) != 0 || buf_f64(bags, row->y) != 0 ||
        buf_u32(bags, (uint32_t)row->rssi) != 0 || buf_u32(bags, (uint32_t)row->freq) != 0 ||
        buf_u8(bags, row->width) != 0 || buf_u8(bags, row->gen) != 0 ||
        buf_u8(bags, (unsigned)row->unplaced) != 0 ||
        put_zstr(bags, row->frame) != 0 || put_zstr(bags, row->level) != 0 || put_zstr(bags, row->run) != 0 ||
        put_zstr(bags, row->bssid) != 0 || put_zstr(bags, row->ssid) != 0) {
        return -1;
    }
    return 0;
}

int walk_live_poses(Walk *w, uint8_t **out, int *out_len) {
    Buf bags;
    int n;
    int left;
    PoseChunk *chunk;
    if (w == NULL || out == NULL || out_len == NULL) return WALK_ENCODE;
    n = __atomic_load_n(&w->nposes_pub, __ATOMIC_ACQUIRE);
    chunk = __atomic_load_n(&w->live_head, __ATOMIC_ACQUIRE);
    buf_init(&bags);
    if (buf_u32(&bags, (uint32_t)n) != 0) {
        buf_free(&bags);
        return WALK_IO;
    }
    left = n;
    while (left > 0 && chunk != NULL) {
        int take = left < POSE_SLOTS ? left : POSE_SLOTS;
        int i;
        for (i = 0; i < take; i++) {
            if (write_pose(&bags, &chunk->row[i]) != 0) {
                buf_free(&bags);
                return WALK_IO;
            }
        }
        left -= take;
        chunk = __atomic_load_n(&chunk->next, __ATOMIC_ACQUIRE);
    }
    *out = bags.p;
    *out_len = bags.n;
    return WALK_OK;
}

int walk_live_poses_into(Walk *w, uint8_t *dst, int cap, int *out_n) {
    uint8_t *owned = NULL;
    int n = 0;
    int rc;
    if (out_n) *out_n = 0;
    rc = walk_live_poses(w, &owned, &n);
    if (rc != WALK_OK) return rc;
    if (out_n) *out_n = n;
    if (dst == NULL || cap < n) {
        free(owned);
        return WALK_ENCODE;
    }
    if (n > 0) memcpy(dst, owned, (size_t)n);
    free(owned);
    return WALK_OK;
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
    if (walk_records_until(schema, bytes, end, &good, &bags, NULL, NULL) != WALK_OK) {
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
    while (cursor + 6 <= end) {
        int type = 0;
        const uint8_t *payload = NULL;
        int payload_len = 0;
        uint32_t length = ru32(file + cursor);
        uint64_t frame = 6ull + length;
        const Rec *rec;
        Val *val = NULL;
        if (frame < 6 || cursor + frame > end) break;
        if (walk_check_frame(file + cursor, (size_t)frame, &type, &payload, &payload_len) != 0) break;
        rec = schema_code(schema, type);
        if (rec == NULL) {
            cursor += frame;
            continue;
        }
        if (strcmp(rec->name, "scan") == 0) {
            if (walk_decode_record(rec, payload, payload_len, &val) != 0 || val == NULL) {
                val_free(val);
                decode_failures++;
                cursor += frame;
                continue;
            }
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

int walk_append_code(Walk *w, int code, const uint8_t *bag, int bag_len) {
    const Rec *rec;
    if (w == NULL || w->schema == NULL) return WALK_ENCODE;
    rec = schema_code(w->schema, code);
    if (rec == NULL) return WALK_ENCODE;
    return walk_append_bag(w, rec->name, bag, bag_len);
}

const char *walk_type_name(Walk *w, int code) {
    const Rec *rec;
    if (w == NULL || w->schema == NULL) return NULL;
    rec = schema_code(w->schema, code);
    return rec == NULL ? NULL : rec->name;
}

static int frame_good(const uint8_t *file, size_t len, size_t at, uint32_t *length, int *type) {
    uint32_t n;
    const uint8_t *payload = NULL;
    int plen = 0;
    int kind = 0;
    if (at + 6 > len) return 0;
    n = ru32(file + at);
    if ((size_t)n > (size_t)INT_MAX) return 0;
    if (at + 6ull + n > len) return 0;
    if (walk_check_frame(file + at, 6ull + n, &kind, &payload, &plen) != 0) return 0;
    if (length) *length = n;
    if (type) *type = kind;
    return 1;
}

int walk_dump(const uint8_t *file, size_t file_len, char **out, int *out_len) {
    int hend;
    Schema *schema = NULL;
    uint64_t end = 0;
    uint64_t cursor;
    Buf text;
    int any = 0;
    if (file == NULL || out == NULL || out_len == NULL) return WALK_ENCODE;
    hend = read_published(file, file_len, NULL, &end);
    if (hend < 0 || schema_parse((char *)file, hend, &schema) != 0) return WALK_ENCODE;
    buf_init(&text);
    cursor = records_begin(schema);
    while (cursor + 6 <= end) {
        uint32_t length = 0;
        int type = 0;
        const uint8_t *payload = NULL;
        int payload_len = 0;
        const Rec *rec;
        Val *val = NULL;
        if (!frame_good(file, (size_t)end, (size_t)cursor, &length, &type)) break;
        if (type == SLOT_CODE) {
            cursor += 6ull + length;
            continue;
        }
        if (any && buf_u8(&text, '\n') != 0) {
            buf_free(&text);
            schema_free(schema);
            return WALK_ENCODE;
        }
        any = 1;
        if (type == SEGMENT_CODE) {
            walk_check_frame(file + cursor, 6ull + length, &type, &payload, &payload_len);
            if (decode_segment_val(payload, payload_len, &val) != 0 || val == NULL) {
                char num[80];
                val_free(val);
                decode_failures++;
                snprintf(num, sizeof(num), "{\"decode_error\":1,\"at\":%llu}", (unsigned long long)cursor);
                if (buf_bytes(&text, num, (int)strlen(num)) != 0) {
                    buf_free(&text);
                    schema_free(schema);
                    return WALK_ENCODE;
                }
                cursor += 6ull + length;
                continue;
            }
            if (val_json(val, &text) != 0) {
                val_free(val);
                buf_free(&text);
                schema_free(schema);
                return WALK_ENCODE;
            }
            val_free(val);
            cursor += 6ull + length;
            continue;
        }
        rec = schema_code(schema, type);
        if (rec == NULL) {
            char num[64];
            snprintf(num, sizeof(num), "{\"unknown_type\":%d}", type);
            if (buf_bytes(&text, num, (int)strlen(num)) != 0) {
                buf_free(&text);
                schema_free(schema);
                return WALK_ENCODE;
            }
            cursor += 6ull + length;
            continue;
        }
        walk_check_frame(file + cursor, 6ull + length, &type, &payload, &payload_len);
        if (walk_decode_record(rec, payload, payload_len, &val) != 0 || val == NULL) {
            char num[80];
            val_free(val);
            decode_failures++;
            snprintf(num, sizeof(num), "{\"decode_error\":1,\"at\":%llu}", (unsigned long long)cursor);
            if (buf_bytes(&text, num, (int)strlen(num)) != 0) {
                buf_free(&text);
                schema_free(schema);
                return WALK_ENCODE;
            }
            cursor += 6ull + length;
            continue;
        }
        if (val_map_get(val, "type") == NULL) {
            val_put(val, "type", seg_str(rec->name));
        }
        if (val_json(val, &text) != 0) {
            val_free(val);
            buf_free(&text);
            schema_free(schema);
            return WALK_ENCODE;
        }
        val_free(val);
        cursor += 6ull + length;
    }
    if (buf_u8(&text, 0) != 0) {
        buf_free(&text);
        schema_free(schema);
        return WALK_ENCODE;
    }
    schema_free(schema);
    *out = (char *)text.p;
    *out_len = text.n > 0 ? text.n - 1 : 0;
    return WALK_OK;
}
