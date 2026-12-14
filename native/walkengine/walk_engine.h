#ifndef WALK_ENGINE_H
#define WALK_ENGINE_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

enum {
    WALK_OK = 0,
    WALK_FULL = 2,
    WALK_ENCODE = 3,
    WALK_IO = 4
};

/* Segment block, type 31. No flag byte. Unknown is the sentinel for that field, and a stored 0 is a real zero.
 * Entries, in order: GPS 60, direction 7, steps 18, bridge 20, anchor 32, calculated 32 (173 bytes total).
 * The bridge is reserved and stays the sentinel.
 * RANGE_BLANK_BYTES is the old host-test blank. The walk file's range slot is 15 bytes of RTT plus 16 of UWB. */
enum {
    RANGE_BLANK_BYTES = 111,
    RANGE_SLOT_BYTES = 31,
    SEGMENT_CODE = 31,
    SEGMENT_ENTRIES = 6,
    SEGMENT_BYTES = 4 + 60 + 7 + 18 + 20 + 32 * 2,
    SEG_PACKED = 16
};

typedef struct Walk Walk;
typedef struct WalkRead WalkRead;

uint64_t walk_default_reserve(void);

/* reserve 0 selects the production reservation. A finished file is mapped read-only. */
int walk_open(Walk **out, const char *path, const char *header, uint64_t reserve);
int walk_open_fd(Walk **out, int fd, const char *header, uint64_t reserve);
int walk_append_bag(Walk *w, const char *type, const uint8_t *bag, int bag_len);
/* A fixed slot. kind 1 is a scan fill, kind 2 is a placement. Score 0 is empty. A higher score replaces. */
int walk_reserve_slot(Walk *w, int kind, uint32_t link, uint32_t cap);
int walk_fill_slot(Walk *w, int kind, uint32_t link, const uint8_t *payload, int payload_len, uint32_t score);
/* One fixed block per segment. Not a two-bank slot. A second reserve of the same id leaves the first. */
int walk_reserve_segment(Walk *w, uint32_t segment_id);
int walk_update_segment(Walk *w, uint32_t segment_id, int entry, const uint8_t *fixed_entry, int entry_len);
int walk_update_segment_packed(Walk *w, uint32_t segment_id, int entry, const double *fields, int n);
/* Direct in-place backfill of a written fixed scan's calculated or BSSID range slots without CRC restamping. */
uint8_t *walk_scan_fixed_ptr(Walk *w, int32_t seq, uint64_t *offset_out);
int walk_scan_backfill_calculated(Walk *w, int32_t seq, const double *fields, int n);
int walk_scan_backfill_bssid_rtt(
    Walk *w, int32_t seq, const uint8_t mac[6],
    int status, double distance_m, double stddev_m, int attempts, int successes, int mc, int az);
int walk_scan_backfill_bssid_uwb(Walk *w, int32_t seq, const uint8_t mac[6], const double *fields, int n);
int walk_range_blank_bytes(void);
int walk_segment_bytes(void);
int walk_append_code(Walk *w, int code, const uint8_t *bag, int bag_len);
const char *walk_type_name(Walk *w, int code);
int walk_records(Walk *w, uint8_t **out, int *out_len);
int walk_handle_add(Walk *w);
Walk *walk_handle_get(int id);
void walk_handle_release(int id);
void walk_test_fallocate(int fail);
void walk_test_fallocate_refuse(int refuse);
int walk_decode_failures(void);
void walk_decode_failures_reset(void);
int walk_dump(const uint8_t *file, size_t file_len, char **out, int *out_len);
int walk_jni_len(size_t n);
int walk_live_poses_into(Walk *w, uint8_t *dst, int cap, int *out_n);
int walk_sync(Walk *w, int do_fsync);
int walk_pending(Walk *w);
void walk_close(Walk *w);

int walk_read_open(WalkRead **out, const char *path);
int walk_read_open_fd(WalkRead **out, int fd);
int walk_read_bags(WalkRead *r, uint8_t **out, int *out_len);
void walk_read_close(WalkRead *r);

/* In-memory reader. Does not map a reservation and does not write. */
int walk_parse(const uint8_t *bytes, int len, uint8_t **out, int *out_len);

/* One JSON object per scan, from the same decoded records. out is malloc'd text. */
int walk_jsonl_scans(const uint8_t *file, int file_len, char **out, int *out_len);

void walk_pos_publish(const double *fields, int n);
int walk_pos_read(double *fields, int n);
void walk_pos_test_stuck(void);
void walk_pos_test_churn(void);
void walk_pos_test_repair(void);

typedef struct StopFix {
    double east;
    double north;
    double alt;
    double sigma;
    double v_sigma;
    double dt_s;
    int has_sigma;
    int has_alt;
    int has_v_sigma;
    int differential;
    int64_t time_ms;
} StopFix;

typedef struct StopMean {
    double east;
    double north;
    double alt;
    double accuracy;
    double vertical_accuracy;
    double n;
    double n_eff;
    double rho;
    double span_s;
    int has_alt;
    int differential;
    int unweighted;
    int ok;
} StopMean;

int walk_stop_mean(const StopFix *fixes, int n, int estimated, double tau_s, int min_fixes, StopMean *out);

/* rows are n triples: delta metres, azimuth degrees, elevation degrees. out is lat, lon, h, accuracy, vertical. */
int walk_solve_diff(
    double bx, double by, double bz,
    const double *rows, int n,
    int has_seed, double seed_lat, double seed_lon, int has_h, double seed_h,
    double age_ms,
    double out[5]);

/* 1 when the received RTCM bytes contain a station and at least one GPS range. */
int walk_rtcm_has_base(const uint8_t *bytes, int len);

/* sats are n quadruples: svid, pseudorange metres, azimuth degrees, elevation degrees. */
int walk_solve_diff_bytes(
    const uint8_t *rtcm, int rtcm_len,
    const double *sats, int n,
    int has_seed, double seed_lat, double seed_lon, int has_h, double seed_h,
    double age_ms,
    double out[5]);

/* 1 when the mapped position moves by at least merge_m, or the rank is better. Accuracy alone does not. A lower grade does not. */
int walk_anchor_move(
    int old_rank, int new_rank, double old_accuracy, double new_accuracy, int venue_tie, int new_grade, int old_grade,
    double moved_m, double merge_m);

/* packed is n quadruples: anchor x, anchor y, range metres, sigma metres. The pose thread publishes; it does not place the path. */
int walk_anchor_pose_solve(const double *packed, int n, double *x_out, double *y_out);
void walk_pos_anchor_start(void);
void walk_pos_anchor_stop(void);
void walk_pos_anchor_offer(const double *packed, int n);
/* Drop every range from the live offer. Does not start the pose thread. */
void walk_pos_anchor_clear(void);
int walk_pos_anchor_count(void);

typedef struct Refilter Refilter;
int walk_refilter_open(Refilter **out, int count);
/* Processes for at most budget_ms and at most 32 records. *generation is the published prefix. *done is 1 at the end. */
int walk_refilter_step(Refilter *r, int budget_ms, int *generation, int *done);
void walk_refilter_close(Refilter *r);

/* Finished-file map. walk_read_open maps the bytes once. walk_read_close unmaps. */
int walk_map_index(WalkRead *r, uint8_t **out, int *out_len);
int walk_map_scan_count(WalkRead *r);
int walk_map_max_seq(WalkRead *r);
int walk_map_poses(WalkRead *r, int limit, uint8_t **out, int *out_len);
int walk_live_poses(Walk *w, uint8_t **out, int *out_len);

/* Fast fold of one stretch. The numeric fit lives here. out is ok, grade, tx, ty, scale, residual, n, first, last, moving. */
void walk_fast_clear(void);
int walk_fast_has(const char *key);
int walk_fast_time(const char *key, int64_t time_ms);
int walk_fast_seed(const char *key, const double *points, int n, const double *settings, double yaw, int gps_frame);
int walk_fast_add(const char *key, const double *point, const double *settings, double yaw, int gps_frame, int ar_frame, double out[10]);

#ifdef __cplusplus
}
#endif

#endif
