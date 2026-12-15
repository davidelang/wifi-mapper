#include "walk_engine.h"
#include "walk_tri.h"

#include <math.h>
#include <pthread.h>
#include <string.h>

/* Dedicated triangulation worker thread and state. Independent of walk_pos; never publishes to walk_pos. */

enum { ANCHOR_CAP = 64 };

typedef struct AnchorRange {
    double x, y, range, sigma;
} AnchorRange;

static pthread_mutex_t pose_mu = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t pose_cv = PTHREAD_COND_INITIALIZER;
static pthread_t pose_thread;
static int pose_started;
static int pose_stop;

/* Legacy simple anchor-offer state (used by walk_host.c). */
static int pose_dirty;
static AnchorRange pose_ranges[ANCHOR_CAP];
static int pose_n;
static int pose_valid;
static double pose_x;
static double pose_y;

/* Dedicated triangulation state. */
static int tri_dirty;
static int tri_busy;
static int tri_has_settings;
static TriSettings tri_settings;
static TriContext tri_ctx;
static TriSample tri_samples[TRI_MAX_SAMPLES];
static int tri_n_samples;
static TriSolution tri_running;
static int tri_has_running;
static uint64_t tri_gen;
static TriMirrorState tri_mirrors;
static TriSegCalcState tri_seg_state;
static int32_t tri_seg_id = -1;

int walk_anchor_pose_solve(const double *packed, int n, double *x_out, double *y_out) {
    TriSample samples[ANCHOR_CAP];
    TriSettings settings;
    TriContext ctx;
    TriSolution sol;
    int i, count = 0;

    if (packed == NULL || x_out == NULL || y_out == NULL || n <= 0) return 0;
    if (n > ANCHOR_CAP) n = ANCHOR_CAP;

    memset(&settings, 0, sizeof(settings));
    settings.outlier_sigma = 3.0;
    settings.unknown_z_m = 0.0;
    settings.rtt_max_stddev_m = 100.0;
    settings.rtt_min_successes = 1;
    settings.rtt_max_m = 10000.0;
    settings.uwb_max_error_m = 100.0;
    settings.uwb_min_count = 1;
    settings.uwb_off_axis_deg = 60.0;
    settings.uwb_angle_weight = 1.0;
    settings.phone_height_m = 1.2;
    settings.phone_height_sigma_m = 0.3;
    settings.tri_degen_err_m = 100.0;
    settings.uwb_angle_sigma_deg = 15.0;
    settings.rtt_noise_floor_m = 1e-4;
    settings.uwb_phone_noise_floor_m = 1e-4;
    settings.uwb_module_noise_floor_m = 1e-4;
    settings.tri_drift_slope_sigma = 100.0;
    settings.tri_3d_min_ranges = 4;
    settings.tri_3d_min_z_spread_m = 1.0;
    settings.tri_mirror_motion_max_m = 20.0;
    settings.field_ut_min = 25.0;
    settings.field_ut_max = 65.0;
    memset(&ctx, 0, sizeof(ctx));

    for (i = 0; i < n; i++) {
        double ax = packed[i * 4];
        double ay = packed[i * 4 + 1];
        double range = packed[i * 4 + 2];
        double sigma = packed[i * 4 + 3];
        if (!isfinite(ax) || !isfinite(ay) || !isfinite(range) || !(sigma > 0.0)) continue;
        memset(&samples[count], 0, sizeof(TriSample));
        samples[count].device_id[0] = (char)('a' + (count % 26));
        samples[count].device_id[1] = (char)('0' + (count / 26));
        samples[count].kind = TRI_KIND_RTT;
        samples[count].has_anchor = 1;
        samples[count].ax = ax;
        samples[count].ay = ay;
        samples[count].distance_m = range;
        samples[count].stddev_m = sigma;
        samples[count].rtt_status = 1;
        samples[count].rtt_attempts = 1;
        samples[count].rtt_successes = 1;
        count++;
    }
    if (count < 2) return 0;
    if (!walk_tri_solve(samples, count, &settings, &ctx, &sol)) return 0;
    if (!sol.solved || !isfinite(sol.x) || !isfinite(sol.y)) return 0;
    *x_out = sol.x;
    *y_out = sol.y;
    return 1;
}

static void publish_pose(const AnchorRange *rows, int n) {
    double packed[ANCHOR_CAP * 4];
    double x = 0;
    double y = 0;
    int i;
    int ok;
    if (n > ANCHOR_CAP) n = ANCHOR_CAP;
    for (i = 0; i < n; i++) {
        packed[i * 4] = rows[i].x;
        packed[i * 4 + 1] = rows[i].y;
        packed[i * 4 + 2] = rows[i].range;
        packed[i * 4 + 3] = rows[i].sigma;
    }
    ok = walk_anchor_pose_solve(packed, n, &x, &y);
    pthread_mutex_lock(&pose_mu);
    if (ok) {
        pose_valid = 1;
        pose_x = x;
        pose_y = y;
    } else {
        pose_valid = 0;
    }
    pthread_mutex_unlock(&pose_mu);
}

static void *pose_loop(void *arg) {
    AnchorRange local_legacy[ANCHOR_CAP];
    TriSample local_tri[TRI_MAX_SAMPLES];
    TriSettings local_settings;
    TriContext local_ctx;
    TriSolution local_sol;
    int legacy_n = 0;
    int do_legacy = 0;
    int tri_n = 0;
    int do_tri = 0;
    uint64_t local_gen = 0;
    (void)arg;

    for (;;) {
        pthread_mutex_lock(&pose_mu);
        while (!pose_stop && !pose_dirty && !tri_dirty) {
            pthread_cond_wait(&pose_cv, &pose_mu);
        }
        if (pose_stop && !pose_dirty && !tri_dirty) {
            pthread_mutex_unlock(&pose_mu);
            break;
        }
        do_legacy = pose_dirty;
        if (do_legacy) {
            legacy_n = pose_n;
            if (legacy_n > ANCHOR_CAP) legacy_n = ANCHOR_CAP;
            memcpy(local_legacy, pose_ranges, (size_t)legacy_n * sizeof(AnchorRange));
            pose_dirty = 0;
        }
        do_tri = tri_dirty && tri_has_settings;
        if (do_tri) {
            tri_n = tri_n_samples;
            if (tri_n > TRI_MAX_SAMPLES) tri_n = TRI_MAX_SAMPLES;
            if (tri_n > 0) memcpy(local_tri, tri_samples, (size_t)tri_n * sizeof(TriSample));
            local_settings = tri_settings;
            local_ctx = tri_ctx;
            local_gen = tri_gen;
            tri_dirty = 0;
            tri_busy = 1;
        } else if (tri_dirty) {
            tri_dirty = 0;
        }
        pthread_mutex_unlock(&pose_mu);

        if (do_legacy && legacy_n > 0) {
            publish_pose(local_legacy, legacy_n);
        }
        if (do_tri) {
            walk_tri_solve(local_tri, tri_n, &local_settings, &local_ctx, &local_sol);
            pthread_mutex_lock(&pose_mu);
            if (local_gen == tri_gen) {
                tri_running = local_sol;
                tri_has_running = 1;
                if (!tri_dirty) tri_busy = 0;
            }
            pthread_mutex_unlock(&pose_mu);
        }
    }
    return NULL;
}

void walk_pos_anchor_start(void) {
    pthread_mutex_lock(&pose_mu);
    if (!pose_started) {
        pose_stop = 0;
        if (pthread_create(&pose_thread, NULL, pose_loop, NULL) == 0) pose_started = 1;
    }
    pthread_mutex_unlock(&pose_mu);
}

void walk_pos_anchor_stop(void) {
    pthread_mutex_lock(&pose_mu);
    if (!pose_started) {
        pthread_mutex_unlock(&pose_mu);
        return;
    }
    pose_stop = 1;
    pthread_cond_signal(&pose_cv);
    pthread_mutex_unlock(&pose_mu);
    pthread_join(pose_thread, NULL);
    pthread_mutex_lock(&pose_mu);
    pose_started = 0;
    pose_stop = 0;
    pose_dirty = 0;
    pose_n = 0;
    pose_valid = 0;
    pose_x = 0;
    pose_y = 0;
    tri_dirty = 0;
    tri_busy = 0;
    tri_n_samples = 0;
    tri_has_running = 0;
    tri_gen++;
    memset(&tri_running, 0, sizeof(tri_running));
    walk_tri_mirrors_reset(&tri_mirrors);
    memset(&tri_seg_state, 0, sizeof(tri_seg_state));
    tri_seg_id = -1;
    pthread_mutex_unlock(&pose_mu);
}

void walk_pos_anchor_offer(const double *packed, int n) {
    int i;
    if (packed == NULL || n <= 0) return;
    if (n > ANCHOR_CAP) n = ANCHOR_CAP;
    walk_pos_anchor_start();
    pthread_mutex_lock(&pose_mu);
    if (!pose_started) {
        pthread_mutex_unlock(&pose_mu);
        return;
    }
    for (i = 0; i < n; i++) {
        pose_ranges[i].x = packed[i * 4];
        pose_ranges[i].y = packed[i * 4 + 1];
        pose_ranges[i].range = packed[i * 4 + 2];
        pose_ranges[i].sigma = packed[i * 4 + 3];
    }
    pose_n = n;
    pose_dirty = 1;
    pthread_cond_signal(&pose_cv);
    pthread_mutex_unlock(&pose_mu);
}

void walk_pos_anchor_clear(void) {
    pthread_mutex_lock(&pose_mu);
    pose_n = 0;
    pose_valid = 0;
    pose_x = 0;
    pose_y = 0;
    if (pose_started) {
        pose_dirty = 1;
        pthread_cond_signal(&pose_cv);
    }
    pthread_mutex_unlock(&pose_mu);
}

int walk_pos_anchor_count(void) {
    int n;
    pthread_mutex_lock(&pose_mu);
    n = pose_n;
    pthread_mutex_unlock(&pose_mu);
    return n;
}

/* ---------- Dedicated Triangulation Worker API ---------- */

void walk_tri_worker_reset_segment(void) {
    pthread_mutex_lock(&pose_mu);
    tri_n_samples = 0;
    tri_dirty = 0;
    tri_busy = 0;
    tri_has_running = 0;
    tri_gen++;
    memset(&tri_running, 0, sizeof(tri_running));
    walk_tri_mirrors_reset(&tri_mirrors);
    memset(&tri_seg_state, 0, sizeof(tri_seg_state));
    tri_seg_id = -1;
    pthread_mutex_unlock(&pose_mu);
}

void walk_tri_worker_begin_window(const TriSettings *settings, const TriContext *ctx) {
    walk_pos_anchor_start();
    pthread_mutex_lock(&pose_mu);
    if (settings != NULL) {
        tri_settings = *settings;
        tri_has_settings = 1;
    }
    if (ctx != NULL) tri_ctx = *ctx;
    tri_n_samples = 0;
    tri_dirty = 0;
    tri_busy = 0;
    tri_has_running = 0;
    tri_gen++;
    memset(&tri_running, 0, sizeof(tri_running));
    pthread_mutex_unlock(&pose_mu);
}

void walk_tri_worker_set_context(const TriSettings *settings, const TriContext *ctx) {
    pthread_mutex_lock(&pose_mu);
    if (settings != NULL) {
        tri_settings = *settings;
        tri_has_settings = 1;
    }
    if (ctx != NULL) tri_ctx = *ctx;
    if (tri_n_samples > 0 && tri_has_settings && pose_started) {
        tri_dirty = 1;
        tri_busy = 1;
        pthread_cond_signal(&pose_cv);
    }
    pthread_mutex_unlock(&pose_mu);
}

void walk_tri_worker_add_sample(const TriSample *sample) {
    if (sample == NULL) return;
    walk_pos_anchor_start();
    pthread_mutex_lock(&pose_mu);
    if (tri_n_samples < TRI_MAX_SAMPLES) {
        tri_samples[tri_n_samples++] = *sample;
    } else {
        memmove(&tri_samples[0], &tri_samples[1], (TRI_MAX_SAMPLES - 1) * sizeof(TriSample));
        tri_samples[TRI_MAX_SAMPLES - 1] = *sample;
    }
    if (tri_has_settings && pose_started) {
        tri_dirty = 1;
        tri_busy = 1;
        pthread_cond_signal(&pose_cv);
    }
    pthread_mutex_unlock(&pose_mu);
}

int walk_tri_worker_get_running(TriSolution *out) {
    int ok = 0;
    if (out == NULL) return 0;
    pthread_mutex_lock(&pose_mu);
    if (tri_has_running) {
        *out = tri_running;
        ok = 1;
    } else {
        memset(out, 0, sizeof(*out));
        out->x = NAN;
        out->y = NAN;
        out->z = NAN;
        out->err_east = NAN;
        out->err_north = NAN;
        out->err_up = NAN;
        out->err_horizontal = NAN;
        out->status_code = TRI_STATUS_INSUFFICIENT;
        out->gps_outcome = TRI_GPS_NONE;
        out->gps_fused = 0;
        out->gps_mahalanobis = NAN;
        out->gps_outlier_sigma = NAN;
    }
    pthread_mutex_unlock(&pose_mu);
    return ok;
}

int walk_tri_worker_is_busy(void) {
    int b;
    pthread_mutex_lock(&pose_mu);
    b = tri_busy || tri_dirty;
    pthread_mutex_unlock(&pose_mu);
    return b;
}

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
    int *n_resolutions_out) {
    TriSample combined[TRI_MAX_SAMPLES];
    int n_base = 0;
    int n_total = 0;
    TriSettings local_settings;
    TriContext local_ctx;
    TriSolution running_sol;
    TriSolution final_sol;
    TriMirrorResolution cur_res;
    int has_settings = 0;
    int has_running = 0;
    int need_running_solve = 0;
    int any_valid_rtt = 0;
    int i;
    int n_res = 0;

    if (n_resolutions_out != NULL) *n_resolutions_out = 0;
    if (final_out == NULL) return 0;
    memset(&final_sol, 0, sizeof(final_sol));
    memset(&cur_res, 0, sizeof(cur_res));

    pthread_mutex_lock(&pose_mu);
    has_settings = tri_has_settings;
    local_settings = tri_settings;
    local_ctx = tri_ctx;
    n_base = tri_n_samples;
    if (n_base > TRI_MAX_SAMPLES) n_base = TRI_MAX_SAMPLES;
    if (n_base > 0) memcpy(combined, tri_samples, (size_t)n_base * sizeof(TriSample));
    has_running = tri_has_running;
    running_sol = tri_running;
    need_running_solve = (tri_dirty || tri_busy || !tri_has_running);
    tri_n_samples = 0;
    tri_dirty = 0;
    tri_busy = 0;
    tri_has_running = 0;
    tri_gen++;
    memset(&tri_running, 0, sizeof(tri_running));
    pthread_mutex_unlock(&pose_mu);

    if (!has_settings) {
        memset(final_out, 0, sizeof(*final_out));
        final_out->x = NAN;
        final_out->y = NAN;
        final_out->z = NAN;
        final_out->err_east = NAN;
        final_out->err_north = NAN;
        final_out->err_up = NAN;
        final_out->err_horizontal = NAN;
        final_out->status_code = TRI_STATUS_INSUFFICIENT;
        final_out->gps_outcome = TRI_GPS_NONE;
        final_out->gps_fused = 0;
        final_out->gps_mahalanobis = NAN;
        final_out->gps_outlier_sigma = NAN;
        return 0;
    }

    if (need_running_solve || !has_running) {
        walk_tri_solve(combined, n_base, &local_settings, &local_ctx, &running_sol);
    }

    if (had_reserved_rtt && extra_rtt != NULL && n_extra_rtt > 0) {
        for (i = 0; i < n_extra_rtt; i++) {
            if (extra_rtt[i].rtt_status == 1 &&
                isfinite(extra_rtt[i].distance_m) &&
                extra_rtt[i].distance_m >= 0.0) {
                any_valid_rtt = 1;
                break;
            }
        }
    }

    if (had_reserved_rtt && any_valid_rtt) {
        n_total = n_base;
        for (i = 0; i < n_extra_rtt && n_total < TRI_MAX_SAMPLES; i++) {
            combined[n_total++] = extra_rtt[i];
        }
        walk_tri_solve(combined, n_total, &local_settings, &local_ctx, &final_sol);
    } else {
        /* No RTT reserved, or every reserved RTT slot was invalid (-1 / status != 1): keep running solution! */
        final_sol = running_sol;
        if (had_reserved_rtt && extra_rtt != NULL && n_extra_rtt > 0) {
            /* Log invalid RTT drops into the solution drops without overwriting the running solution. */
            TriSolution rtt_only;
            walk_tri_solve(extra_rtt, n_extra_rtt, &local_settings, &local_ctx, &rtt_only);
            for (i = 0; i < rtt_only.n_drops && final_sol.n_drops < TRI_MAX_DROPS; i++) {
                final_sol.drops[final_sol.n_drops++] = rtt_only.drops[i];
                final_sol.n_dropped_samples += (int)rtt_only.drops[i].count;
            }
            if (!final_sol.solved && !final_sol.mirror_present &&
                final_sol.status_code == TRI_STATUS_INSUFFICIENT && rtt_only.status_code == TRI_STATUS_FAILED) {
                final_sol.status_code = TRI_STATUS_FAILED;
            }
        }
    }

    if (motion != NULL) {
        pthread_mutex_lock(&pose_mu);
        if (segment_id >= 0 && tri_seg_id >= 0 && segment_id != tri_seg_id) {
            walk_tri_mirrors_reset(&tri_mirrors);
            memset(&tri_seg_state, 0, sizeof(tri_seg_state));
        }
        if (segment_id >= 0) tri_seg_id = segment_id;
        n_res = walk_tri_mirrors_step(
            &tri_mirrors,
            scan_seq,
            segment_id,
            t_s,
            &final_sol,
            motion,
            &local_ctx,
            &local_settings,
            resolutions_out,
            max_resolutions,
            &cur_res);
        pthread_mutex_unlock(&pose_mu);

        if (cur_res.winner != 0 && !final_sol.solved && final_sol.mirror_present) {
            /* Current 2-range mirror was simultaneously resolved via venue motion against a prior mirror! */
            final_sol.solved = 1;
            final_sol.dim = 2;
            final_sol.status_code = TRI_STATUS_OK;
            final_sol.mirror_present = 0;
            final_sol.x = cur_res.x;
            final_sol.y = cur_res.y;
            final_sol.z = NAN;
            final_sol.has_z = 0;
            final_sol.cov[0] = cur_res.cov[0];
            final_sol.cov[1] = cur_res.cov[1];
            final_sol.cov[2] = 0.0;
            final_sol.cov[3] = cur_res.cov[2];
            final_sol.cov[4] = 0.0;
            final_sol.cov[5] = 0.0;
            final_sol.err_east = cur_res.err_east;
            final_sol.err_north = cur_res.err_north;
            final_sol.err_up = NAN;
            final_sol.has_err_up = 0;
            final_sol.err_horizontal = cur_res.err_horizontal;
        }
    }

    if (final_sol.solved && gps != NULL && gps->valid) {
        walk_tri_fuse_gps(&final_sol, gps, local_settings.outlier_sigma);
    }

    *final_out = final_sol;
    if (n_resolutions_out != NULL) *n_resolutions_out = n_res;
    return final_sol.solved;
}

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
    int *seg_updated_out) {
    int n_res = 0;
    int solved;
    int seg_updated = 0;
    TriContext local_ctx;
    int i;

    if (seg_updated_out != NULL) *seg_updated_out = 0;
    solved = walk_tri_worker_commit(
        extra_rtt, n_extra_rtt, had_reserved_rtt,
        scan_seq, segment_id, t_s, motion, gps,
        final_out, resolutions_out, max_resolutions, &n_res);
    if (n_resolutions_out != NULL) *n_resolutions_out = n_res;

    pthread_mutex_lock(&pose_mu);
    local_ctx = tri_ctx;
    pthread_mutex_unlock(&pose_mu);

    for (i = 0; i < n_res; i++) {
        int bf = 0;
        if (w != NULL && resolutions_out != NULL) {
            double fields[7] = {
                resolutions_out[i].x,
                resolutions_out[i].y,
                NAN,
                resolutions_out[i].err_east,
                resolutions_out[i].err_north,
                NAN,
                resolutions_out[i].err_horizontal
            };
            if (walk_scan_backfill_calculated(w, resolutions_out[i].scan_seq, fields, 7) == WALK_OK) {
                bf = 1;
            }
        }
        if (backfilled_out != NULL) backfilled_out[i] = bf;
        if (w != NULL && segment_id >= 0 && resolutions_out != NULL) {
            TriSegProjection proj;
            walk_tri_project_mirror_segment_start(&resolutions_out[i], &local_ctx, fill_accuracy_m, &proj);
            if (proj.valid) {
                int upd;
                pthread_mutex_lock(&pose_mu);
                upd = walk_tri_update_segment_calculated(w, (uint32_t)segment_id, &tri_seg_state, &proj);
                pthread_mutex_unlock(&pose_mu);
                if (upd > 0) seg_updated = 1;
            }
        }
    }

    if (w != NULL && segment_id >= 0 && solved && final_out != NULL) {
        TriSegProjection proj;
        walk_tri_project_segment_start(final_out, motion, &local_ctx, fill_accuracy_m, &proj);
        if (proj.valid) {
            int upd;
            pthread_mutex_lock(&pose_mu);
            upd = walk_tri_update_segment_calculated(w, (uint32_t)segment_id, &tri_seg_state, &proj);
            pthread_mutex_unlock(&pose_mu);
            if (upd > 0) seg_updated = 1;
        }
    }

    if (seg_updated_out != NULL) *seg_updated_out = seg_updated;
    return solved;
}

void walk_tri_worker_stop(void) {
    walk_pos_anchor_stop();
}
