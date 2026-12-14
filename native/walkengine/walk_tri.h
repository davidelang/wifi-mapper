#ifndef WALK_TRI_H
#define WALK_TRI_H

#include "walk_engine.h"

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

enum {
    TRI_KIND_RTT = 1,
    TRI_KIND_UWB_PHONE = 2,
    TRI_KIND_UWB_MODULE = 3,

    TRI_EBYTE_OK = 1,
    TRI_EBYTE_ZERO = 2,
    TRI_EBYTE_REJECTED = 3,
    TRI_EBYTE_UNPARSED = 4,

    TRI_ATT_NONE = 0,
    TRI_ATT_ORIENT_Q = 1,
    TRI_ATT_HEADING = 2,
    TRI_ATT_ARCORE = 3,

    TRI_STATUS_OK = 0,
    TRI_STATUS_MOVING = 1,
    TRI_STATUS_FAILED = 2,
    TRI_STATUS_INSUFFICIENT = 3,
    TRI_STATUS_MIRROR = 4,

    TRI_GPS_NONE = 0,
    TRI_GPS_FUSED = 1,
    TRI_GPS_REJECTED = 2,

    TRI_MAX_SAMPLES = 512,
    TRI_MAX_DEVICES = 64,
    TRI_MAX_DROPS = 128,
    TRI_MAX_MIRRORS = 64
};

typedef struct TriSettings {
    double outlier_sigma;
    double unknown_z_m;
    double rtt_max_stddev_m;
    int rtt_min_successes;
    double rtt_max_m;
    double uwb_max_error_m;
    int uwb_min_count;
    double uwb_off_axis_deg;
    double uwb_angle_weight;
    double uwb_module_offset_m;
    double uwb_module_offset_sigma_m;
    double uwb_phone_offset_m;
    double uwb_phone_offset_sigma_m;
    double rtt_offset_m;
    double rtt_offset_sigma_m;
    double phone_height_m;
    double phone_height_sigma_m;
    double tri_degen_err_m;
    double uwb_angle_sigma_deg;
    double rtt_noise_floor_m;
    double uwb_phone_noise_floor_m;
    double uwb_module_noise_floor_m;
    double tri_drift_slope_sigma;
    int tri_3d_min_ranges;
    double tri_3d_min_z_spread_m;
    double tri_mirror_motion_max_m;
    double field_ut_min;
    double field_ut_max;
} TriSettings;

typedef struct TriContext {
    int has_venue_north;
    double venue_north_deg;
    double venue_north_sigma_deg;
    int has_declination;
} TriContext;

typedef struct TriSample {
    char device_id[32];
    int kind;
    double t_s;
    int moving;

    int has_anchor;
    double ax;
    double ay;
    double az;
    int has_az;
    double sigma_h;
    int has_sigma_v;
    double sigma_v;
    int other_floor;

    double distance_m;
    double stddev_m;

    int rtt_status;
    int rtt_attempts;
    int rtt_successes;

    int ebyte_qual;
    int ebyte_stale;
    int ebyte_buffered;

    int has_azimuth;
    double azimuth_deg;
    int has_azimuth_err;
    double azimuth_err_deg;
    int has_elevation;
    double elevation_deg;
    int has_elevation_err;
    double elevation_err_deg;

    int has_orient_q;
    double qx;
    double qy;
    double qz;
    double qw;
    int orient_is_true;

    int has_heading;
    double heading_rad;
    int heading_is_true;
    int has_heading_err;
    double heading_err_rad;

    int has_field_ut;
    double field_ut;

    int att_source;
} TriSample;

typedef struct TriDrop {
    char device[32];
    int kind;
    char reason[32];
    uint32_t count;
} TriDrop;

typedef struct TriCombinedDevice {
    char device_id[32];
    int kind;
    double ax;
    double ay;
    double az;
    int has_az;
    double sigma_h;
    int has_sigma_v;
    double sigma_v;
    double range_m;
    double sigma_r_base;
    int n_used;

    int has_abs_bearing;
    double abs_bearing_rad;
    double abs_sigma_theta;

    int has_shared_bearing;
    double shared_bearing_rad;
    double shared_az_sigma;
} TriCombinedDevice;

typedef struct TriSolution {
    int solved;
    int dim;
    int used_direction;
    int status_code;

    double x;
    double y;
    double z;
    int has_z;

    /* Symmetric covariance in m^2: xx, xy, xz, yy, yz, zz */
    double cov[6];
    double err_east;
    double err_north;
    double err_up;
    int has_err_up;
    double err_horizontal;

    int mirror_present;
    double mirror_a_x;
    double mirror_a_y;
    double mirror_a_cov[3]; /* xx, xy, yy */
    double mirror_a_err_e;
    double mirror_a_err_n;
    double mirror_a_err_h;

    double mirror_b_x;
    double mirror_b_y;
    double mirror_b_cov[3]; /* xx, xy, yy */
    double mirror_b_err_e;
    double mirror_b_err_n;
    double mirror_b_err_h;

    int n_combined_ranges;
    int n_raw_samples;
    int n_moving_samples;
    int n_dropped_samples;

    TriCombinedDevice combined[TRI_MAX_DEVICES];
    int n_combined;

    TriDrop drops[TRI_MAX_DROPS];
    int n_drops;

    int gps_outcome; /* TRI_GPS_NONE, TRI_GPS_FUSED, TRI_GPS_REJECTED */
    int gps_fused;
    double gps_mahalanobis;
    double gps_outlier_sigma;
} TriSolution;

typedef struct TriGpsTie {
    int valid;
    double x;
    double y;
    double fix_sigma_m;
    double tie_center_x;
    double tie_center_y;
    double tie_row_sigma_m;
    double tie_residual_m;
    double north_sigma_deg;
} TriGpsTie;

typedef struct TriMotionSnap {
    int has_ar;
    double ar_tx;
    double ar_ty;
    double ar_tz;
    double ar_cum_err;

    int has_seg_dir;
    double seg_dir_rad;
    double seg_dir_err_rad;
    int seg_dir_is_true;

    int has_steps;
    double steps_x;
    double steps_y;
    double steps_dx;
    double steps_dy;
    double steps_err;
    double steps_dist_since_open;
    int steps_is_true;
} TriMotionSnap;

typedef struct TriPendingMirror {
    int active;
    int32_t scan_seq;
    int32_t segment_id;
    double t_s;

    double a_x, a_y;
    double a_cov[3];
    double a_err_e, a_err_n, a_err_h;

    double b_x, b_y;
    double b_cov[3];
    double b_err_e, b_err_n, b_err_h;

    TriMotionSnap motion;
} TriPendingMirror;

typedef struct TriMirrorState {
    TriPendingMirror items[TRI_MAX_MIRRORS];
    int count;
} TriMirrorState;

typedef struct TriMirrorResolution {
    int32_t scan_seq;
    int32_t segment_id;
    int winner; /* 1 = A, 2 = B */
    double x;
    double y;
    double cov[3]; /* xx, xy, yy */
    double err_east;
    double err_north;
    double err_horizontal;
    char note[64];
    TriMotionSnap motion;
} TriMirrorResolution;

typedef struct TriSegProjection {
    int valid;
    int is_fill;
    double x;
    double y;
    double z;
    int has_z;
    double err_east;
    double err_north;
    double err_up;
    int has_err_up;
    double err_horizontal;
    double projection_err;
    int has_projection_err;
    double total_err;
} TriSegProjection;

typedef struct TriSegCalcState {
    int has_stored;
    int stored_is_fill;
    double stored_total;
} TriSegCalcState;

/* Core solver entry point: per-device combining + joint 2D/3D nonlinear solve + exact 2-range mirrors. */
int walk_tri_solve(
    const TriSample *samples,
    int n_samples,
    const TriSettings *settings,
    const TriContext *ctx,
    TriSolution *out);

/* Compute venue-frame 2x2 GPS tie covariance cov_gps[3] = {xx, xy, yy}. Returns 1 on success. */
int walk_tri_gps_tie_cov(const TriGpsTie *gps, double cov_gps[3]);

/* Post-solve inverse-variance GPS tie fusion with Mahalanobis-distance consistency check against outlier_sigma.
 * Only runs when sol->solved == 1 and gps->valid == 1. Returns 1 if fused, 0 if omitted or not applicable. */
int walk_tri_fuse_gps(TriSolution *sol, const TriGpsTie *gps, double outlier_sigma);

/* Open mirror list management (per active segment). */
void walk_tri_mirrors_reset(TriMirrorState *state);

/*
 * Process a committed scan's solution against open mirrors:
 * - Prunes pending mirrors whose displacement exceeds tri_mirror_motion_max_m.
 * - Attempts to resolve pending mirrors using the current solution, current combined ranges/angles,
 *   or venue-frame motion.
 * - If current scan is itself an unresolved mirror and was not resolved against an earlier mirror,
 *   enqueues it into the open mirror list.
 * - If current scan is an unresolved mirror that resolves via venue motion against an earlier mirror,
 *   populates *cur_resolved_out (setting cur_resolved_out->winner != 0) as well as resolutions[].
 * Returns number of prior mirrors written to resolutions[].
 */
int walk_tri_mirrors_step(
    TriMirrorState *state,
    int32_t scan_seq,
    int32_t segment_id,
    double t_s,
    const TriSolution *sol,
    const TriMotionSnap *motion,
    const TriContext *ctx,
    const TriSettings *settings,
    TriMirrorResolution *resolutions,
    int max_resolutions,
    TriMirrorResolution *cur_resolved_out);

/* Project a resolved calculated position back to segment start, or produce the 1000 m fill. */
void walk_tri_project_segment_start(
    const TriSolution *sol,
    const TriMotionSnap *motion,
    const TriContext *ctx,
    double fill_accuracy_m,
    TriSegProjection *out);

/* Project a resolved mirror back to segment start using the mirror's original motion snapshot. */
void walk_tri_project_mirror_segment_start(
    const TriMirrorResolution *res,
    const TriContext *ctx,
    double fill_accuracy_m,
    TriSegProjection *out);

/* Compare and update segment_start.calculated (entry 5) in w via walk_update_segment_packed.
 * Returns 1 if replaced, 0 if kept existing, negative on encode/IO error. */
int walk_tri_update_segment_calculated(
    Walk *w,
    uint32_t segment_id,
    TriSegCalcState *state,
    const TriSegProjection *cand);

/* Dedicated triangulation worker thread API (independent of walk_pos). */
void walk_tri_worker_reset_segment(void);
void walk_tri_worker_begin_window(const TriSettings *settings, const TriContext *ctx);
void walk_tri_worker_set_context(const TriSettings *settings, const TriContext *ctx);
void walk_tri_worker_add_sample(const TriSample *sample);
int walk_tri_worker_get_running(TriSolution *out);
int walk_tri_worker_is_busy(void);
int walk_tri_worker_commit(
    const TriSample *extra_rtt,
    int n_extra_rtt,
    int had_reserved_rtt,
    int32_t scan_seq,
    int32_t segment_id,
    double t_s,
    const TriMotionSnap *motion,
    const TriGpsTie *gps,
    TriSolution *final_out,
    TriMirrorResolution *resolutions_out,
    int max_resolutions,
    int *n_resolutions_out);
int walk_tri_worker_commit_walk(
    Walk *w,
    const TriSample *extra_rtt,
    int n_extra_rtt,
    int had_reserved_rtt,
    int32_t scan_seq,
    int32_t segment_id,
    double t_s,
    const TriMotionSnap *motion,
    const TriGpsTie *gps,
    double fill_accuracy_m,
    TriSolution *final_out,
    TriMirrorResolution *resolutions_out,
    int *backfilled_out,
    int max_resolutions,
    int *n_resolutions_out,
    int *seg_updated_out);
void walk_tri_worker_stop(void);

#ifdef __cplusplus
}
#endif

#endif
