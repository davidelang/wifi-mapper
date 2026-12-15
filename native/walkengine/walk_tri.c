#include "walk_tri.h"

#include <math.h>
#include <stdlib.h>
#include <string.h>

#ifndef M_PI
#define M_PI 3.14159265358979323846
#endif

static double deg2rad(double d) { return d * (M_PI / 180.0); }

static double wrap_pi(double a) {
    a = fmod(a + M_PI, 2.0 * M_PI);
    if (a < 0.0) a += 2.0 * M_PI;
    return a - M_PI;
}

static void record_drop(TriSolution *out, const char *device, int kind, const char *reason, uint32_t count) {
    int i;
    if (out == NULL || count == 0) return;
    out->n_dropped_samples += (int)count;
    for (i = 0; i < out->n_drops; i++) {
        if (out->drops[i].kind == kind &&
            strncmp(out->drops[i].device, device, sizeof(out->drops[i].device) - 1) == 0 &&
            strncmp(out->drops[i].reason, reason, sizeof(out->drops[i].reason) - 1) == 0) {
            out->drops[i].count += count;
            return;
        }
    }
    if (out->n_drops >= TRI_MAX_DROPS) return;
    memset(&out->drops[out->n_drops], 0, sizeof(TriDrop));
    strncpy(out->drops[out->n_drops].device, device != NULL ? device : "", sizeof(out->drops[out->n_drops].device) - 1);
    out->drops[out->n_drops].kind = kind;
    strncpy(out->drops[out->n_drops].reason, reason != NULL ? reason : "", sizeof(out->drops[out->n_drops].reason) - 1);
    out->drops[out->n_drops].count = count;
    out->n_drops++;
}

static int cmp_double(const void *a, const void *b) {
    double da = *(const double *)a;
    double db = *(const double *)b;
    if (da < db) return -1;
    if (da > db) return 1;
    return 0;
}

static double median_sorted(const double *v, int n) {
    if (n <= 0) return NAN;
    if ((n & 1) == 1) return v[n / 2];
    return 0.5 * (v[n / 2 - 1] + v[n / 2]);
}

static double median_copy(const double *v, int n) {
    double buf[TRI_MAX_SAMPLES];
    if (n <= 0) return NAN;
    if (n > TRI_MAX_SAMPLES) n = TRI_MAX_SAMPLES;
    memcpy(buf, v, (size_t)n * sizeof(double));
    qsort(buf, (size_t)n, sizeof(double), cmp_double);
    return median_sorted(buf, n);
}

/* Rotate vector v_phone by unit quaternion q=(qx,qy,qz,qw) from phone frame to ENU frame. */
static int rotate_by_quat(
    double qx, double qy, double qz, double qw,
    double vx, double vy, double vz,
    double *ox, double *oy, double *oz) {
    double nrm = sqrt(qx * qx + qy * qy + qz * qz + qw * qw);
    double tx, ty, tz;
    if (!isfinite(nrm) || nrm < 1e-9) return 0;
    qx /= nrm;
    qy /= nrm;
    qz /= nrm;
    qw /= nrm;
    tx = 2.0 * (qy * vz - qz * vy);
    ty = 2.0 * (qz * vx - qx * vz);
    tz = 2.0 * (qx * vy - qy * vx);
    *ox = vx + qw * tx + (qy * tz - qz * ty);
    *oy = vy + qw * ty + (qz * tx - qx * tz);
    *oz = vz + qw * tz + (qx * ty - qy * tx);
    return 1;
}

/* Rotate ENU (east, north) into venue (x, y) by theta = true_north_deg clockwise from true north to venue +y. */
static void enu_to_venue(double east, double north, double true_north_deg, double *vx, double *vy) {
    double rad = deg2rad(true_north_deg);
    double c = cos(rad);
    double s = sin(rad);
    *vx = east * c - north * s;
    *vy = east * s + north * c;
}

/* Rotate ARCore horizontal (tx, -tz) into true ENU (east, north) by SEG_DIRECTION heading (radians). */
static void ar_to_enu(double ar_x, double ar_y, double seg_dir_rad, double *east, double *north) {
    double c = cos(seg_dir_rad);
    double s = sin(seg_dir_rad);
    *east = ar_x * c + ar_y * s;
    *north = -ar_x * s + ar_y * c;
}

static void cov2_metrics(double cxx, double cxy, double cyy, double *ee, double *en, double *eh) {
    double tr = cxx + cyy;
    double diff = cxx - cyy;
    double lmax = 0.5 * (tr + hypot(diff, 2.0 * cxy));
    if (lmax < 0.0) lmax = 0.0;
    *ee = sqrt(cxx > 0.0 ? cxx : 0.0);
    *en = sqrt(cyy > 0.0 ? cyy : 0.0);
    *eh = sqrt(lmax);
}

static int invert_sym_2x2(double h00, double h01, double h11, double *c00, double *c01, double *c11) {
    double det;
    double scale;
    if (!isfinite(h00) || !isfinite(h01) || !isfinite(h11)) return 0;
    if (!(h00 > 1e-12) || !(h11 > 1e-12)) return 0;
    det = h00 * h11 - h01 * h01;
    scale = 0.5 * (h00 + h11);
    if (!(det > 1e-10 * scale * scale)) return 0;
    *c00 = h11 / det;
    *c01 = -h01 / det;
    *c11 = h00 / det;
    return isfinite(*c00) && isfinite(*c01) && isfinite(*c11);
}

static int invert_sym_3x3(const double h[6], double c[6]) {
    /* h = [h00, h01, h02, h11, h12, h22] */
    double l00, l10, l11, l20, l21, l22;
    double d11, d22;
    double minl, maxl;
    double i00, i10, i11, i20, i21, i22;
    if (!(h[0] > 1e-12) || !(h[3] > 1e-12) || !(h[5] > 1e-12)) return 0;
    l00 = sqrt(h[0]);
    l10 = h[1] / l00;
    d11 = h[3] - l10 * l10;
    if (!(d11 > 1e-12)) return 0;
    l11 = sqrt(d11);
    l20 = h[2] / l00;
    l21 = (h[4] - l20 * l10) / l11;
    d22 = h[5] - l20 * l20 - l21 * l21;
    if (!(d22 > 1e-12)) return 0;
    l22 = sqrt(d22);

    minl = fmin(l00, fmin(l11, l22));
    maxl = fmax(l00, fmax(l11, l22));
    if (!(maxl > 0.0) || minl / maxl < 1e-5) return 0;

    i00 = 1.0 / l00;
    i11 = 1.0 / l11;
    i22 = 1.0 / l22;
    i10 = -l10 * i00 * i11;
    i21 = -l21 * i11 * i22;
    i20 = -(l20 * i00 + l21 * i10) * i22;

    /* Cov = L^-T * L^-1 */
    c[0] = i00 * i00 + i10 * i10 + i20 * i20;
    c[1] = i10 * i11 + i20 * i21;
    c[2] = i20 * i22;
    c[3] = i11 * i11 + i21 * i21;
    c[4] = i21 * i22;
    c[5] = i22 * i22;
    return isfinite(c[0]) && isfinite(c[1]) && isfinite(c[2]) &&
           isfinite(c[3]) && isfinite(c[4]) && isfinite(c[5]);
}

static int solve_sym_2x2(double h00, double h01, double h11, double g0, double g1, double *dx, double *dy) {
    double det = h00 * h11 - h01 * h01;
    if (!isfinite(det) || fabs(det) < 1e-18) return 0;
    *dx = (h11 * g0 - h01 * g1) / det;
    *dy = (h00 * g1 - h01 * g0) / det;
    return isfinite(*dx) && isfinite(*dy);
}

static int solve_sym_3x3(const double h[6], const double g[3], double d[3]) {
    double c[6];
    if (!invert_sym_3x3(h, c)) return 0;
    d[0] = c[0] * g[0] + c[1] * g[1] + c[2] * g[2];
    d[1] = c[1] * g[0] + c[3] * g[1] + c[4] * g[2];
    d[2] = c[2] * g[0] + c[4] * g[1] + c[5] * g[2];
    return isfinite(d[0]) && isfinite(d[1]) && isfinite(d[2]);
}

typedef struct CleanPoint {
    double t_s;
    double r;
    double stddev_m;
    int orig_idx;
} CleanPoint;

static int cmp_clean_time(const void *a, const void *b) {
    double ta = ((const CleanPoint *)a)->t_s;
    double tb = ((const CleanPoint *)b)->t_s;
    if (ta < tb) return -1;
    if (ta > tb) return 1;
    return 0;
}

static double device_offset(int kind, const TriSettings *s) {
    if (kind == TRI_KIND_RTT) return s->rtt_offset_m;
    if (kind == TRI_KIND_UWB_PHONE) return s->uwb_phone_offset_m;
    return s->uwb_module_offset_m;
}

static double device_offset_sigma(int kind, const TriSettings *s) {
    if (kind == TRI_KIND_RTT) return s->rtt_offset_sigma_m;
    if (kind == TRI_KIND_UWB_PHONE) return s->uwb_phone_offset_sigma_m;
    return s->uwb_module_offset_sigma_m;
}

static double device_noise_floor(int kind, const TriSettings *s) {
    if (kind == TRI_KIND_RTT) return s->rtt_noise_floor_m;
    if (kind == TRI_KIND_UWB_PHONE) return s->uwb_phone_noise_floor_m;
    return s->uwb_module_noise_floor_m;
}

static int device_min_count(int kind, const TriSettings *s) {
    if (kind == TRI_KIND_RTT) return 1;
    return s->uwb_min_count > 0 ? s->uwb_min_count : 1;
}

/* Compute unit direction in ENU (or shared heading frame) for one phone UWB sighting.
 * Returns 1 if usable for shared-frame angle, sets *can_abs = 1 if usable for absolute bearing. */
static int sighting_direction(
    const TriSample *sp,
    int window_att_source,
    const TriSettings *s,
    const TriContext *ctx,
    double *shared_bearing_out,
    double *abs_bearing_out,
    int *can_abs_out,
    double *az_err_rad_out,
    double *heading_err_rad_out,
    TriSolution *sol_out) {
    double az_rad, el_rad;
    double px, py, pz;
    double ex, ey, ez;
    double vx, vy;
    double hnorm;
    double az_err_rad;
    double h_err_rad;
    int can_abs = 0;

    *can_abs_out = 0;
    if (!sp->has_azimuth || !isfinite(sp->azimuth_deg)) return 0;
    if (fabs(sp->azimuth_deg) > s->uwb_off_axis_deg) {
        record_drop(sol_out, sp->device_id, sp->kind, "uwb_off_axis", 1);
        return 0;
    }
    if (sp->has_elevation && isfinite(sp->elevation_deg)) {
        if (fabs(sp->elevation_deg) > s->uwb_off_axis_deg) {
            record_drop(sol_out, sp->device_id, sp->kind, "uwb_off_axis", 1);
            return 0;
        }
        el_rad = deg2rad(sp->elevation_deg);
    } else {
        /* Azimuth-only: el = 0 upright projection. */
        el_rad = 0.0;
    }
    az_rad = deg2rad(sp->azimuth_deg);

    /* Never mix attitude sources within one window. */
    if (window_att_source == TRI_ATT_ORIENT_Q) {
        if (sp->att_source == TRI_ATT_ARCORE || !sp->has_orient_q) return 0;
        /* Upright Android/FiRa UWB phone axes: +X right, +Y up, -Z back-camera boresight. */
        px = cos(el_rad) * sin(az_rad);
        py = sin(el_rad);
        pz = -cos(el_rad) * cos(az_rad);
        if (!rotate_by_quat(sp->qx, sp->qy, sp->qz, sp->qw, px, py, pz, &ex, &ey, &ez)) return 0;
        hnorm = hypot(ex, ey);
        if (hnorm < 1e-4) return 0;
        *shared_bearing_out = atan2(ex, ey);
        can_abs = (ctx->has_venue_north && ctx->has_declination && sp->orient_is_true);
    } else if (window_att_source == TRI_ATT_HEADING) {
        if (sp->att_source == TRI_ATT_ARCORE || !sp->has_heading || !isfinite(sp->heading_rad)) return 0;
        ex = cos(el_rad) * sin(sp->heading_rad + az_rad);
        ey = cos(el_rad) * cos(sp->heading_rad + az_rad);
        ez = sin(el_rad);
        hnorm = hypot(ex, ey);
        if (hnorm < 1e-4) return 0;
        *shared_bearing_out = atan2(ex, ey);
        can_abs = (ctx->has_venue_north && ctx->has_declination && sp->heading_is_true);
    } else {
        return 0;
    }

    /* Gate absolute bearings on nearest magnetometer field_ut in band. */
    if (can_abs) {
        if (!sp->has_field_ut || !isfinite(sp->field_ut) ||
            sp->field_ut < s->field_ut_min || sp->field_ut > s->field_ut_max) {
            record_drop(sol_out, sp->device_id, sp->kind, "bad_field_ut", 1);
            can_abs = 0;
        }
    }

    if (can_abs) {
        enu_to_venue(ex, ey, ctx->venue_north_deg, &vx, &vy);
        *abs_bearing_out = atan2(vx, vy);
        *can_abs_out = 1;
    }

    az_err_rad = (sp->has_azimuth_err && isfinite(sp->azimuth_err_deg) && sp->azimuth_err_deg > 0.0)
        ? deg2rad(sp->azimuth_err_deg)
        : deg2rad(s->uwb_angle_sigma_deg > 0.0 ? s->uwb_angle_sigma_deg : 15.0);
    h_err_rad = (sp->has_heading_err && isfinite(sp->heading_err_rad) && sp->heading_err_rad >= 0.0)
        ? sp->heading_err_rad
        : 0.0;
    *az_err_rad_out = az_err_rad;
    *heading_err_rad_out = h_err_rad;
    return 1;
}

static int combine_devices(
    const TriSample *samples,
    int n_samples,
    const TriSettings *s,
    const TriContext *ctx,
    TriSolution *out,
    int *placed_raw_count_out) {
    int i, j;
    int group_used[TRI_MAX_SAMPLES];
    int window_att_source = TRI_ATT_NONE;
    int placed_raw = 0;

    if (n_samples > TRI_MAX_SAMPLES) n_samples = TRI_MAX_SAMPLES;
    memset(group_used, 0, sizeof(group_used));

    /* Choose one attitude source for the entire window: prefer orient_q (rotation vector),
     * falling back to upright heading only when orient_q is absent. Never mix with ARCore. */
    for (i = 0; i < n_samples; i++) {
        if (samples[i].kind != TRI_KIND_UWB_PHONE) continue;
        if (samples[i].att_source == TRI_ATT_ARCORE) continue;
        if (samples[i].has_orient_q &&
            (samples[i].att_source == TRI_ATT_ORIENT_Q || samples[i].att_source == TRI_ATT_NONE)) {
            window_att_source = TRI_ATT_ORIENT_Q;
            break;
        }
    }
    if (window_att_source == TRI_ATT_NONE) {
        for (i = 0; i < n_samples; i++) {
            if (samples[i].kind != TRI_KIND_UWB_PHONE) continue;
            if (samples[i].att_source == TRI_ATT_ARCORE) continue;
            if (samples[i].has_heading && isfinite(samples[i].heading_rad)) {
                window_att_source = TRI_ATT_HEADING;
                break;
            }
        }
    }

    for (i = 0; i < n_samples; i++) {
        const TriSample *head = &samples[i];
        CleanPoint clean[TRI_MAX_SAMPLES];
        int n_clean = 0;
        double offset = device_offset(head->kind, s);
        double offset_sigma = device_offset_sigma(head->kind, s);
        double noise_floor = device_noise_floor(head->kind, s);
        int min_cnt = device_min_count(head->kind, s);
        int group_had_moving = 0;
        int group_had_placed = 0;
        int start = 0;
        int trimmed = 0;

        if (group_used[i]) continue;

        /* Gather all samples for this (device_id, kind). */
        for (j = i; j < n_samples; j++) {
            const TriSample *sp = &samples[j];
            double corrected;
            if (group_used[j]) continue;
            if (sp->kind != head->kind) continue;
            if (strncmp(sp->device_id, head->device_id, sizeof(head->device_id) - 1) != 0) continue;
            group_used[j] = 1;
            out->n_raw_samples++;

            if (!sp->has_anchor || !isfinite(sp->ax) || !isfinite(sp->ay)) {
                record_drop(out, sp->device_id, sp->kind, "unplaced_anchor", 1);
                continue;
            }
            if (sp->other_floor && !sp->has_az) {
                record_drop(out, sp->device_id, sp->kind, "other_floor_no_z", 1);
                continue;
            }
            group_had_placed = 1;
            placed_raw++;

            if (sp->moving) {
                group_had_moving = 1;
                out->n_moving_samples++;
                record_drop(out, sp->device_id, sp->kind, "moving", 1);
                continue;
            }

            if (sp->kind == TRI_KIND_RTT) {
                if (sp->rtt_status != 1 || !isfinite(sp->distance_m) || sp->distance_m < 0.0) {
                    record_drop(out, sp->device_id, sp->kind, "rtt_invalid_status", 1);
                    continue;
                }
                if (sp->rtt_successes < s->rtt_min_successes) {
                    record_drop(out, sp->device_id, sp->kind, "rtt_min_successes", 1);
                    continue;
                }
                if (isfinite(sp->stddev_m) && sp->stddev_m > s->rtt_max_stddev_m) {
                    record_drop(out, sp->device_id, sp->kind, "rtt_max_stddev", 1);
                    continue;
                }
                corrected = sp->distance_m + offset;
                if (corrected < 0.0) corrected = 0.0;
                if (corrected > s->rtt_max_m) {
                    record_drop(out, sp->device_id, sp->kind, "rtt_max_m", 1);
                    continue;
                }
            } else if (sp->kind == TRI_KIND_UWB_MODULE) {
                if (sp->ebyte_qual != TRI_EBYTE_OK) {
                    const char *reason = sp->ebyte_qual == TRI_EBYTE_ZERO ? "ebyte_zero"
                        : (sp->ebyte_qual == TRI_EBYTE_REJECTED ? "ebyte_rejected" : "ebyte_unparsed");
                    record_drop(out, sp->device_id, sp->kind, reason, 1);
                    continue;
                }
                if (sp->ebyte_stale) {
                    record_drop(out, sp->device_id, sp->kind, "ebyte_stale", 1);
                    continue;
                }
                /* Non-stale buffered lines are kept. */
                if (!isfinite(sp->distance_m) || sp->distance_m <= 0.0) {
                    record_drop(out, sp->device_id, sp->kind, "invalid_distance", 1);
                    continue;
                }
                corrected = sp->distance_m + offset;
                if (corrected < 0.0) corrected = 0.0;
            } else {
                /* Phone UWB */
                if (!isfinite(sp->distance_m) || sp->distance_m < 0.0) {
                    record_drop(out, sp->device_id, sp->kind, "invalid_distance", 1);
                    continue;
                }
                if (isfinite(sp->stddev_m) && sp->stddev_m > 0.0 && sp->stddev_m > s->uwb_max_error_m) {
                    record_drop(out, sp->device_id, sp->kind, "uwb_max_error", 1);
                    continue;
                }
                corrected = sp->distance_m + offset;
                if (corrected < 0.0) corrected = 0.0;
            }

            clean[n_clean].t_s = isfinite(sp->t_s) ? sp->t_s : 0.0;
            clean[n_clean].r = corrected;
            clean[n_clean].stddev_m = (isfinite(sp->stddev_m) && sp->stddev_m > 0.0) ? sp->stddev_m : NAN;
            clean[n_clean].orig_idx = j;
            n_clean++;
        }

        if (!group_had_placed) continue;
        if (n_clean == 0) {
            (void)group_had_moving;
            continue;
        }

        /* Step 3: Linear range-vs-time drift test trimming early drifting samples. */
        qsort(clean, (size_t)n_clean, sizeof(CleanPoint), cmp_clean_time);
        while (n_clean - start >= 3) {
            int rem = n_clean - start;
            double tm = 0.0, rm = 0.0, stt = 0.0, str = 0.0, rss = 0.0;
            double b, a, se, se_eff, se_b;
            int k;
            for (k = start; k < n_clean; k++) {
                tm += clean[k].t_s;
                rm += clean[k].r;
            }
            tm /= (double)rem;
            rm /= (double)rem;
            for (k = start; k < n_clean; k++) {
                double dt = clean[k].t_s - tm;
                double dr = clean[k].r - rm;
                stt += dt * dt;
                str += dt * dr;
            }
            if (stt <= 1e-12) break;
            b = str / stt;
            a = rm - b * tm;
            for (k = start; k < n_clean; k++) {
                double e = clean[k].r - (a + b * clean[k].t_s);
                rss += e * e;
            }
            se = sqrt(rss / (double)(rem - 2));
            se_eff = fmax(se, noise_floor > 1e-6 ? noise_floor : 0.05);
            se_b = se_eff / sqrt(stt);
            if (fabs(b) > s->tri_drift_slope_sigma * se_b) {
                start++;
                trimmed++;
                record_drop(out, head->device_id, head->kind, "drift_trim", 1);
            } else {
                break;
            }
        }

        /* Compact after drift trim. */
        if (start > 0) {
            memmove(clean, clean + start, (size_t)(n_clean - start) * sizeof(CleanPoint));
            n_clean -= start;
        }

        /* Step 4: Median + outlier_sigma * MAD rejection. */
        if (n_clean >= 3) {
            double vals[TRI_MAX_SAMPLES];
            double devs[TRI_MAX_SAMPLES];
            double med, mad, scale;
            int kept = 0;
            int k;
            for (k = 0; k < n_clean; k++) vals[k] = clean[k].r;
            med = median_copy(vals, n_clean);
            for (k = 0; k < n_clean; k++) devs[k] = fabs(clean[k].r - med);
            mad = median_copy(devs, n_clean);
            scale = fmax(1.4826 * mad, noise_floor > 1e-6 ? noise_floor : 0.05);
            for (k = 0; k < n_clean; k++) {
                if (fabs(clean[k].r - med) <= s->outlier_sigma * scale) {
                    clean[kept++] = clean[k];
                } else {
                    record_drop(out, head->device_id, head->kind, "outlier", 1);
                }
            }
            n_clean = kept;
        }

        if (n_clean < min_cnt) {
            record_drop(out, head->device_id, head->kind, trimmed > 0 ? "drift_reject" : "min_count", 1);
            continue;
        }

        if (out->n_combined >= TRI_MAX_DEVICES) continue;

        /* Step 5: Median range and spread / sqrt(n) floored at noise floor + offset sigma. */
        {
            TriCombinedDevice *dev = &out->combined[out->n_combined];
            double vals[TRI_MAX_SAMPLES];
            double stds[TRI_MAX_SAMPLES];
            int n_stds = 0;
            double mean = 0.0;
            double var_sum = 0.0;
            double spread = 0.0;
            double err_rand;
            int k;
            const TriSample *anchor_ref = &samples[clean[0].orig_idx];

            memset(dev, 0, sizeof(*dev));
            strncpy(dev->device_id, head->device_id, sizeof(dev->device_id) - 1);
            dev->kind = head->kind;
            dev->ax = anchor_ref->ax;
            dev->ay = anchor_ref->ay;
            dev->az = anchor_ref->az;
            dev->has_az = anchor_ref->has_az && isfinite(anchor_ref->az);
            dev->sigma_h = (isfinite(anchor_ref->sigma_h) && anchor_ref->sigma_h >= 0.0) ? anchor_ref->sigma_h : 0.0;
            dev->has_sigma_v = anchor_ref->has_sigma_v && isfinite(anchor_ref->sigma_v) && anchor_ref->sigma_v >= 0.0;
            dev->sigma_v = dev->has_sigma_v ? anchor_ref->sigma_v : 0.0;
            dev->n_used = n_clean;

            for (k = 0; k < n_clean; k++) {
                vals[k] = clean[k].r;
                mean += clean[k].r;
                if (isfinite(clean[k].stddev_m) && clean[k].stddev_m > 0.0) {
                    stds[n_stds++] = clean[k].stddev_m;
                }
            }
            mean /= (double)n_clean;
            dev->range_m = median_copy(vals, n_clean);

            if (n_clean >= 2) {
                for (k = 0; k < n_clean; k++) {
                    double d = clean[k].r - mean;
                    var_sum += d * d;
                }
                spread = sqrt(var_sum / (double)(n_clean - 1));
                if (head->kind == TRI_KIND_RTT && n_stds > 0) {
                    double med_std = median_copy(stds, n_stds);
                    if (med_std > spread) spread = med_std;
                }
            } else if (n_stds > 0) {
                spread = stds[0];
            } else {
                spread = noise_floor;
            }

            err_rand = spread / sqrt((double)n_clean);
            if (err_rand < noise_floor) err_rand = noise_floor;
            dev->sigma_r_base = hypot(err_rand, offset_sigma >= 0.0 ? offset_sigma : 0.0);
            if (!(dev->sigma_r_base > 1e-6)) dev->sigma_r_base = 1e-3;

            /* Combine phone UWB angles from the surviving clean samples. */
            if (head->kind == TRI_KIND_UWB_PHONE && window_att_source != TRI_ATT_NONE) {
                double sh_sin = 0.0, sh_cos = 0.0;
                double ab_sin = 0.0, ab_cos = 0.0;
                int n_sh = 0, n_ab = 0;
                double az_errs[TRI_MAX_SAMPLES];
                double h_errs[TRI_MAX_SAMPLES];
                for (k = 0; k < n_clean; k++) {
                    const TriSample *sp = &samples[clean[k].orig_idx];
                    double sb = 0.0, ab = 0.0, aerr = 0.0, herr = 0.0;
                    int can_abs = 0;
                    if (sighting_direction(sp, window_att_source, s, ctx, &sb, &ab, &can_abs, &aerr, &herr, out)) {
                        sh_sin += sin(sb);
                        sh_cos += cos(sb);
                        az_errs[n_sh] = aerr;
                        h_errs[n_sh] = herr;
                        n_sh++;
                        if (can_abs) {
                            ab_sin += sin(ab);
                            ab_cos += cos(ab);
                            n_ab++;
                        }
                    }
                }
                if (n_sh > 0 && hypot(sh_sin, sh_cos) > 1e-6) {
                    double az_sig = median_copy(az_errs, n_sh);
                    dev->has_shared_bearing = 1;
                    dev->shared_bearing_rad = atan2(sh_sin, sh_cos);
                    dev->shared_az_sigma = az_sig;
                    if (n_ab > 0 && hypot(ab_sin, ab_cos) > 1e-6) {
                        double h_sig = median_copy(h_errs, n_sh);
                        double n_sig = deg2rad(ctx->venue_north_sigma_deg >= 0.0 ? ctx->venue_north_sigma_deg : 0.0);
                        dev->has_abs_bearing = 1;
                        dev->abs_bearing_rad = atan2(ab_sin, ab_cos);
                        dev->abs_sigma_theta = sqrt(az_sig * az_sig + h_sig * h_sig + n_sig * n_sig);
                    }
                }
            }

            out->n_combined++;
        }
    }

    out->n_combined_ranges = out->n_combined;
    *placed_raw_count_out = placed_raw;
    return out->n_combined;
}

/* Total range variance at current estimate (x, y, z) including anchor sigma_h/sigma_v along LOS
 * and 2D phone_height_sigma_m or unknown_z_m inflation. */
static double range_variance_at(
    const TriCombinedDevice *d,
    double x, double y, double z,
    int is_3d,
    const TriSettings *s,
    double *pred_out,
    double *ux_out, double *uy_out, double *uz_out) {
    double dx = x - d->ax;
    double dy = y - d->ay;
    double dz;
    double dh = hypot(dx, dy);
    double dist;
    double u_horiz, u_up;
    double var = d->sigma_r_base * d->sigma_r_base;

    if (d->has_az) {
        dz = is_3d ? (z - d->az) : (s->phone_height_m - d->az);
    } else {
        dz = 0.0;
    }
    dist = sqrt(dx * dx + dy * dy + dz * dz);
    if (dist < 1e-6) {
        u_horiz = 1.0;
        u_up = 0.0;
        if (ux_out) *ux_out = 1.0;
        if (uy_out) *uy_out = 0.0;
        if (uz_out) *uz_out = 0.0;
    } else {
        u_horiz = dh / dist;
        u_up = fabs(dz) / dist;
        if (ux_out) *ux_out = dx / dist;
        if (uy_out) *uy_out = dy / dist;
        if (uz_out) *uz_out = dz / dist;
    }
    if (pred_out) *pred_out = dist;

    /* Whole sigma_h along horizontal LOS, sigma_v along vertical LOS when present. */
    var += (d->sigma_h * u_horiz) * (d->sigma_h * u_horiz);
    if (d->has_sigma_v) {
        var += (d->sigma_v * u_up) * (d->sigma_v * u_up);
    }

    if (d->has_az) {
        if (!is_3d) {
            var += (s->phone_height_sigma_m * u_up) * (s->phone_height_sigma_m * u_up);
        }
    } else {
        var += s->unknown_z_m * s->unknown_z_m;
    }

    if (var < 1e-8) var = 1e-8;
    return var;
}

typedef struct GnResult {
    int ok;
    int dim;
    double x, y, z;
    double cov[6];
    double cost;
} GnResult;

/* Evaluate weighted nonlinear least-squares cost, gradient, and Gauss-Newton Hessian (2D or 3D). */
static double eval_normal_eq(
    const TriCombinedDevice *devs,
    int n,
    int is_3d,
    int use_angles,
    const TriSettings *s,
    double x, double y, double z,
    double h[6],
    double g[3]) {
    int i;
    double cost = 0.0;
    int shared_ref = -1;
    int any_abs = 0;

    memset(h, 0, 6 * sizeof(double));
    memset(g, 0, 3 * sizeof(double));

    for (i = 0; i < n; i++) {
        double pred = 0.0, ux = 0.0, uy = 0.0, uz = 0.0;
        double var = range_variance_at(&devs[i], x, y, z, is_3d, s, &pred, &ux, &uy, &uz);
        double w = 1.0 / var;
        double r = pred - devs[i].range_m;
        double jz = (is_3d && devs[i].has_az) ? uz : 0.0;

        cost += w * r * r;
        h[0] += w * ux * ux;
        h[1] += w * ux * uy;
        h[3] += w * uy * uy;
        g[0] += w * ux * r;
        g[1] += w * uy * r;
        if (is_3d) {
            h[2] += w * ux * jz;
            h[4] += w * uy * jz;
            h[5] += w * jz * jz;
            g[2] += w * jz * r;
        }
        if (devs[i].has_abs_bearing) any_abs = 1;
        if (shared_ref < 0 && devs[i].has_shared_bearing) shared_ref = i;
    }

    if (!use_angles || !(s->uwb_angle_weight > 0.0)) return cost;

    /* Absolute bearing constraints (when gated & available). */
    for (i = 0; i < n; i++) {
        double dx, dy, dh2, dh, beta_pred, e_theta, r_scale, res;
        double jx, jy, denom, w;
        if (!devs[i].has_abs_bearing) continue;
        dx = devs[i].ax - x;
        dy = devs[i].ay - y;
        dh2 = dx * dx + dy * dy;
        if (dh2 < 1e-6) continue;
        dh = sqrt(dh2);
        beta_pred = atan2(dx, dy);
        e_theta = wrap_pi(beta_pred - devs[i].abs_bearing_rad);
        r_scale = devs[i].range_m > 0.1 ? devs[i].range_m : dh;
        res = e_theta * r_scale;
        /* d(atan2(ax - x, ay - y))/dx = -(ay - y)/dh^2, /dy = +(ax - x)/dh^2 */
        jx = r_scale * (-dy / dh2);
        jy = r_scale * (dx / dh2);
        denom = (r_scale * devs[i].abs_sigma_theta) * (r_scale * devs[i].abs_sigma_theta) +
                devs[i].sigma_h * devs[i].sigma_h;
        if (denom < 1e-8) denom = 1e-8;
        w = s->uwb_angle_weight / denom;

        cost += w * res * res;
        h[0] += w * jx * jx;
        h[1] += w * jx * jy;
        h[3] += w * jy * jy;
        g[0] += w * jx * res;
        g[1] += w * jy * res;
    }

    /* Pairwise shared-frame angle difference constraints when absolute bearings are not available. */
    if (!any_abs && shared_ref >= 0) {
        const TriCombinedDevice *d0 = &devs[shared_ref];
        double dx0 = d0->ax - x;
        double dy0 = d0->ay - y;
        double dh0_2 = dx0 * dx0 + dy0 * dy0;
        if (dh0_2 >= 1e-6) {
            double beta0 = atan2(dx0, dy0);
            double j0x = -dy0 / dh0_2;
            double j0y = dx0 / dh0_2;
            double r0 = d0->range_m > 0.1 ? d0->range_m : sqrt(dh0_2);
            for (i = shared_ref + 1; i < n; i++) {
                const TriCombinedDevice *di = &devs[i];
                double dxi, dyi, dhi_2, betai, d_meas, d_pred, e_diff;
                double ri, r_eff, jx, jy, var_rad, w, res;
                if (!di->has_shared_bearing) continue;
                dxi = di->ax - x;
                dyi = di->ay - y;
                dhi_2 = dxi * dxi + dyi * dyi;
                if (dhi_2 < 1e-6) continue;
                betai = atan2(dxi, dyi);
                d_meas = wrap_pi(di->shared_bearing_rad - d0->shared_bearing_rad);
                d_pred = wrap_pi(betai - beta0);
                e_diff = wrap_pi(d_pred - d_meas);
                ri = di->range_m > 0.1 ? di->range_m : sqrt(dhi_2);
                r_eff = sqrt(r0 * ri);
                res = e_diff * r_eff;
                jx = r_eff * ((-dyi / dhi_2) - j0x);
                jy = r_eff * ((dxi / dhi_2) - j0y);
                var_rad = d0->shared_az_sigma * d0->shared_az_sigma +
                          di->shared_az_sigma * di->shared_az_sigma +
                          (d0->sigma_h / r0) * (d0->sigma_h / r0) +
                          (di->sigma_h / ri) * (di->sigma_h / ri);
                if (var_rad < 1e-10) var_rad = 1e-10;
                w = s->uwb_angle_weight / (r_eff * r_eff * var_rad);

                cost += w * res * res;
                h[0] += w * jx * jx;
                h[1] += w * jx * jy;
                h[3] += w * jy * jy;
                g[0] += w * jx * res;
                g[1] += w * jy * res;
            }
        }
    }

    return cost;
}

static void run_lm(
    const TriCombinedDevice *devs,
    int n,
    int is_3d,
    int use_angles,
    const TriSettings *s,
    double x0, double y0, double z0,
    GnResult *out) {
    double x = x0, y = y0, z = z0;
    double lambda = 1e-4;
    double h[6], g[3];
    double cost;
    int iter;

    memset(out, 0, sizeof(*out));
    out->dim = is_3d ? 3 : 2;
    cost = eval_normal_eq(devs, n, is_3d, use_angles, s, x, y, z, h, g);

    for (iter = 0; iter < 40; iter++) {
        double hd[6];
        double step[3] = {0.0, 0.0, 0.0};
        double nx, ny, nz, ncost;
        double htmp[6], gtmp[3];
        int solved_step = 0;

        memcpy(hd, h, sizeof(hd));
        hd[0] += lambda * (hd[0] + 1.0);
        hd[3] += lambda * (hd[3] + 1.0);
        if (is_3d) hd[5] += lambda * (hd[5] + 1.0);

        if (is_3d) {
            solved_step = solve_sym_3x3(hd, g, step);
        } else {
            solved_step = solve_sym_2x2(hd[0], hd[1], hd[3], g[0], g[1], &step[0], &step[1]);
        }

        if (!solved_step) {
            lambda *= 10.0;
            if (lambda > 1e8) break;
            continue;
        }

        nx = x - step[0];
        ny = y - step[1];
        nz = is_3d ? (z - step[2]) : z;
        ncost = eval_normal_eq(devs, n, is_3d, use_angles, s, nx, ny, nz, htmp, gtmp);
        if (isfinite(ncost) && ncost <= cost + 1e-12) {
            double move = is_3d ? sqrt(step[0] * step[0] + step[1] * step[1] + step[2] * step[2])
                                : hypot(step[0], step[1]);
            x = nx;
            y = ny;
            z = nz;
            cost = ncost;
            memcpy(h, htmp, sizeof(h));
            memcpy(g, gtmp, sizeof(g));
            lambda = fmax(lambda * 0.3, 1e-9);
            if (move < 1e-6) break;
        } else {
            lambda *= 10.0;
            if (lambda > 1e8) break;
        }
    }

    /* Recompute pure undamped Hessian H = J^T W J at converged solution for covariance. */
    cost = eval_normal_eq(devs, n, is_3d, use_angles, s, x, y, z, h, g);
    if (!isfinite(x) || !isfinite(y) || (is_3d && !isfinite(z))) return;

    if (is_3d) {
        if (!invert_sym_3x3(h, out->cov)) return;
    } else {
        double c00 = 0.0, c01 = 0.0, c11 = 0.0;
        if (!invert_sym_2x2(h[0], h[1], h[3], &c00, &c01, &c11)) return;
        out->cov[0] = c00;
        out->cov[1] = c01;
        out->cov[3] = c11;
    }
    out->ok = 1;
    out->x = x;
    out->y = y;
    out->z = z;
    out->cost = cost;
}

/* Horizontal radius for 2D slant model: sqrt(max(0, r^2 - dz^2)) when anchor has z. */
static double horiz_radius_2d(const TriCombinedDevice *d, const TriSettings *s) {
    if (!d->has_az) return d->range_m;
    {
        double dz = s->phone_height_m - d->az;
        double h2 = d->range_m * d->range_m - dz * dz;
        return h2 > 0.0 ? sqrt(h2) : 0.0;
    }
}

/* Exact 2-circle intersection. Returns:
 * 0 if anchors colocated,
 * 1 if tangent/near-tangent collapsed to single point (ax, ay),
 * 2 if two distinct intersections (ax, ay) and (bx, by). */
static int circle_intersections(
    double x1, double y1, double r1,
    double x2, double y2, double r2,
    double *ax, double *ay,
    double *bx, double *by,
    double *ux_out, double *uy_out,
    double *h_out) {
    double dx = x2 - x1;
    double dy = y2 - y1;
    double d = hypot(dx, dy);
    double ux, uy, px, py, a, h2;
    if (d < 1e-6) return 0;
    ux = dx / d;
    uy = dy / d;
    px = -uy;
    py = ux;
    if (ux_out) *ux_out = ux;
    if (uy_out) *uy_out = uy;

    a = (r1 * r1 - r2 * r2 + d * d) / (2.0 * d);
    h2 = r1 * r1 - a * a;
    if (h2 <= 1e-12) {
        /* Tangent or slight noisy miss: project along anchor line weighted by radii. */
        double mx, my;
        if (r1 + r2 < d) {
            double frac = r1 / fmax(r1 + r2, 1e-6);
            mx = x1 + ux * (r1 + 0.5 * (d - r1 - r2) * (2.0 * frac));
            my = y1 + uy * (r1 + 0.5 * (d - r1 - r2) * (2.0 * frac));
        } else {
            mx = x1 + a * ux;
            my = y1 + a * uy;
        }
        *ax = mx;
        *ay = my;
        *bx = mx;
        *by = my;
        if (h_out) *h_out = 0.0;
        return 1;
    }
    {
        double h = sqrt(h2);
        *ax = x1 + a * ux + h * px;
        *ay = y1 + a * uy + h * py;
        *bx = x1 + a * ux - h * px;
        *by = y1 + a * uy - h * py;
        if (h_out) *h_out = h;
        return 2;
    }
}

/* Linearized trilateration seed for N >= 3 ranges (2D or 3D). */
static int lls_seed(
    const TriCombinedDevice *devs, int n, int is_3d, const TriSettings *s,
    double *x_out, double *y_out, double *z_out) {
    double ata[6] = {0, 0, 0, 0, 0, 0};
    double atb[3] = {0, 0, 0};
    double x0 = devs[0].ax, y0 = devs[0].ay;
    double z0 = (is_3d && devs[0].has_az) ? devs[0].az : 0.0;
    double r0 = is_3d ? devs[0].range_m : horiz_radius_2d(&devs[0], s);
    int i;
    for (i = 1; i < n; i++) {
        double xi = devs[i].ax, yi = devs[i].ay;
        double zi = (is_3d && devs[i].has_az) ? devs[i].az : 0.0;
        double ri = is_3d ? devs[i].range_m : horiz_radius_2d(&devs[i], s);
        double a0 = 2.0 * (xi - x0);
        double a1 = 2.0 * (yi - y0);
        double a2 = is_3d ? 2.0 * (zi - z0) : 0.0;
        double b = (xi * xi - x0 * x0) + (yi * yi - y0 * y0) + (is_3d ? (zi * zi - z0 * z0) : 0.0) -
                   (ri * ri - r0 * r0);
        ata[0] += a0 * a0;
        ata[1] += a0 * a1;
        ata[3] += a1 * a1;
        atb[0] += a0 * b;
        atb[1] += a1 * b;
        if (is_3d) {
            ata[2] += a0 * a2;
            ata[4] += a1 * a2;
            ata[5] += a2 * a2;
            atb[2] += a2 * b;
        }
    }
    if (is_3d) {
        double sol[3];
        if (!solve_sym_3x3(ata, atb, sol)) return 0;
        *x_out = sol[0];
        *y_out = sol[1];
        *z_out = sol[2];
        return 1;
    } else {
        double sx = 0.0, sy = 0.0;
        if (!solve_sym_2x2(ata[0], ata[1], ata[3], atb[0], atb[1], &sx, &sy)) return 0;
        *x_out = sx;
        *y_out = sy;
        *z_out = s->phone_height_m;
        return 1;
    }
}

static void populate_solution_from_gn(const GnResult *gn, int used_direction, TriSolution *out) {
    out->solved = 1;
    out->dim = gn->dim;
    out->used_direction = used_direction;
    out->status_code = TRI_STATUS_OK;
    out->x = gn->x;
    out->y = gn->y;
    out->z = gn->dim == 3 ? gn->z : NAN;
    out->has_z = (gn->dim == 3);
    memcpy(out->cov, gn->cov, sizeof(out->cov));
    cov2_metrics(gn->cov[0], gn->cov[1], gn->cov[3], &out->err_east, &out->err_north, &out->err_horizontal);
    if (gn->dim == 3) {
        out->has_err_up = 1;
        out->err_up = sqrt(gn->cov[5] > 0.0 ? gn->cov[5] : 0.0);
    } else {
        out->has_err_up = 0;
        out->err_up = NAN;
    }
}

static int has_usable_angles(const TriCombinedDevice *devs, int n) {
    int i, n_shared = 0;
    for (i = 0; i < n; i++) {
        if (devs[i].has_abs_bearing) return 1;
        if (devs[i].has_shared_bearing) n_shared++;
    }
    return n_shared >= 2;
}

static void try_seed_gn(
    const TriCombinedDevice *devs, int n, int is_3d, int use_angles, const TriSettings *s,
    double sx, double sy, double sz, GnResult *best) {
    GnResult cand;
    run_lm(devs, n, is_3d, use_angles, s, sx, sy, sz, &cand);
    if (cand.ok && (!best->ok || cand.cost < best->cost)) {
        *best = cand;
    }
}

static GnResult solve_multistart(
    const TriCombinedDevice *devs, int n, int is_3d, int use_angles, const TriSettings *s) {
    GnResult best;
    double cx = 0.0, cy = 0.0, cz = s->phone_height_m;
    double lx = 0.0, ly = 0.0, lz = s->phone_height_m;
    int i, j;

    memset(&best, 0, sizeof(best));
    for (i = 0; i < n; i++) {
        cx += devs[i].ax;
        cy += devs[i].ay;
    }
    cx /= (double)n;
    cy /= (double)n;

    if (lls_seed(devs, n, is_3d, s, &lx, &ly, &lz)) {
        try_seed_gn(devs, n, is_3d, use_angles, s, lx, ly, lz, &best);
    }
    try_seed_gn(devs, n, is_3d, use_angles, s, cx, cy, cz, &best);

    /* Try circle intersections of anchor pairs (critical for near-collinear/degenerate geometry). */
    for (i = 0; i < n && i < 6; i++) {
        for (j = i + 1; j < n && j < 6; j++) {
            double ax, ay, bx, by;
            int nc = circle_intersections(
                devs[i].ax, devs[i].ay, horiz_radius_2d(&devs[i], s),
                devs[j].ax, devs[j].ay, horiz_radius_2d(&devs[j], s),
                &ax, &ay, &bx, &by, NULL, NULL, NULL);
            if (nc >= 1) try_seed_gn(devs, n, is_3d, use_angles, s, ax, ay, cz, &best);
            if (nc == 2) try_seed_gn(devs, n, is_3d, use_angles, s, bx, by, cz, &best);
        }
    }

    /* Try bearing seeds when angles are enabled. */
    if (use_angles) {
        for (i = 0; i < n; i++) {
            if (!devs[i].has_abs_bearing) continue;
            double rh = horiz_radius_2d(&devs[i], s);
            double bx = devs[i].ax - rh * sin(devs[i].abs_bearing_rad);
            double by = devs[i].ay - rh * cos(devs[i].abs_bearing_rad);
            try_seed_gn(devs, n, is_3d, use_angles, s, bx, by, cz, &best);
        }
    }

    return best;
}

int walk_tri_solve(
    const TriSample *samples,
    int n_samples,
    const TriSettings *settings,
    const TriContext *ctx,
    TriSolution *out) {
    int placed_raw = 0;
    int n;

    if (settings == NULL || ctx == NULL || out == NULL) return 0;
    memset(out, 0, sizeof(*out));
    out->x = NAN;
    out->y = NAN;
    out->z = NAN;
    out->err_east = NAN;
    out->err_north = NAN;
    out->err_up = NAN;
    out->err_horizontal = NAN;
    out->mirror_a_x = NAN;
    out->mirror_a_y = NAN;
    out->mirror_b_x = NAN;
    out->mirror_b_y = NAN;
    out->status_code = TRI_STATUS_INSUFFICIENT;
    out->gps_outcome = TRI_GPS_NONE;
    out->gps_fused = 0;
    out->gps_mahalanobis = NAN;
    out->gps_outlier_sigma = NAN;

    if (samples == NULL || n_samples <= 0) return 0;

    n = combine_devices(samples, n_samples, settings, ctx, out, &placed_raw);

    if (n == 0) {
        if (out->n_moving_samples > 0) out->status_code = TRI_STATUS_MOVING;
        else if (placed_raw > 0) out->status_code = TRI_STATUS_FAILED;
        else out->status_code = TRI_STATUS_INSUFFICIENT;
        return 0;
    }

    /* Case 1: 1 combined range -> requires usable absolute bearing. */
    if (n == 1) {
        const TriCombinedDevice *d = &out->combined[0];
        if (!d->has_abs_bearing) {
            out->status_code = (out->n_moving_samples > 0) ? TRI_STATUS_MOVING : TRI_STATUS_INSUFFICIENT;
            return 0;
        }
        {
            double rh = horiz_radius_2d(d, settings);
            double x0 = d->ax - rh * sin(d->abs_bearing_rad);
            double y0 = d->ay - rh * cos(d->abs_bearing_rad);
            GnResult gn;
            run_lm(out->combined, 1, 0, 1, settings, x0, y0, settings->phone_height_m, &gn);
            if (!gn.ok) {
                out->status_code = TRI_STATUS_FAILED;
                return 0;
            }
            populate_solution_from_gn(&gn, 1, out);
            return 1;
        }
    }

    /* Case 2: 2 combined ranges -> exact circle intersections + optional UWB direction or midpoint collapse. */
    if (n == 2) {
        const TriCombinedDevice *d0 = &out->combined[0];
        const TriCombinedDevice *d1 = &out->combined[1];
        double r0 = horiz_radius_2d(d0, settings);
        double r1 = horiz_radius_2d(d1, settings);
        double ax = 0.0, ay = 0.0, bx = 0.0, by = 0.0;
        double ux = 1.0, uy = 0.0, h_chord = 0.0;
        int nc = circle_intersections(d0->ax, d0->ay, r0, d1->ax, d1->ay, r1, &ax, &ay, &bx, &by, &ux, &uy, &h_chord);

        if (nc == 0) {
            /* Colocated anchors: only solvable if an absolute bearing exists. */
            if (has_usable_angles(out->combined, 2) && (d0->has_abs_bearing || d1->has_abs_bearing)) {
                GnResult gn = solve_multistart(out->combined, 2, 0, 1, settings);
                if (gn.ok) {
                    populate_solution_from_gn(&gn, 1, out);
                    return 1;
                }
            }
            out->status_code = TRI_STATUS_FAILED;
            return 0;
        }

        /* If UWB direction is available (absolute bearing OR shared-frame angle difference), solve jointly! */
        if (has_usable_angles(out->combined, 2)) {
            GnResult ga, gb, best;
            memset(&ga, 0, sizeof(ga));
            memset(&gb, 0, sizeof(gb));
            run_lm(out->combined, 2, 0, 1, settings, ax, ay, settings->phone_height_m, &ga);
            if (nc == 2) run_lm(out->combined, 2, 0, 1, settings, bx, by, settings->phone_height_m, &gb);
            if (ga.ok && gb.ok) {
                best = (ga.cost <= gb.cost) ? ga : gb;
                populate_solution_from_gn(&best, 1, out);
                return 1;
            } else if (ga.ok) {
                populate_solution_from_gn(&ga, 1, out);
                return 1;
            } else if (gb.ok) {
                populate_solution_from_gn(&gb, 1, out);
                return 1;
            }
        }

        /* Distance-only 2-range geometry: compute covariance at each intersection and test midpoint collapse. */
        {
            double ha[6], ga_vec[3], hb[6], gb_vec[3];
            double ca00 = 0, ca01 = 0, ca11 = 0;
            double cb00 = 0, cb01 = 0, cb11 = 0;
            double ea_e = INFINITY, ea_n = INFINITY, ea_h = INFINITY;
            double eb_e = INFINITY, eb_n = INFINITY, eb_h = INFINITY;
            int a_ok, b_ok;
            double sep = hypot(ax - bx, ay - by);

            eval_normal_eq(out->combined, 2, 0, 0, settings, ax, ay, settings->phone_height_m, ha, ga_vec);
            a_ok = invert_sym_2x2(ha[0], ha[1], ha[3], &ca00, &ca01, &ca11);
            if (a_ok) cov2_metrics(ca00, ca01, ca11, &ea_e, &ea_n, &ea_h);

            eval_normal_eq(out->combined, 2, 0, 0, settings, bx, by, settings->phone_height_m, hb, gb_vec);
            b_ok = invert_sym_2x2(hb[0], hb[1], hb[3], &cb00, &cb01, &cb11);
            if (b_ok) cov2_metrics(cb00, cb01, cb11, &eb_e, &eb_n, &eb_h);

            if (nc == 1 || !a_ok || !b_ok || sep < ea_h + eb_h) {
                /* Collapse to midpoint with a real physical covariance! */
                double mx = 0.5 * (ax + bx);
                double my = 0.5 * (ay + by);
                double v0 = range_variance_at(d0, mx, my, settings->phone_height_m, 0, settings, NULL, NULL, NULL, NULL);
                double v1 = range_variance_at(d1, mx, my, settings->phone_height_m, 0, settings, NULL, NULL, NULL, NULL);
                double var_u = 1.0 / ((1.0 / v0) + (1.0 / v1));
                double r_eff = fmax(fmax(r0, r1), 0.1);
                double chord_var = 2.0 * r_eff * sqrt(v0 + v1);
                double var_p = h_chord * h_chord + chord_var;
                double px = -uy, py = ux;
                double cxx = var_u * ux * ux + var_p * px * px;
                double cxy = var_u * ux * uy + var_p * px * py;
                double cyy = var_u * uy * uy + var_p * py * py;

                out->solved = 1;
                out->dim = 2;
                out->used_direction = 0;
                out->status_code = TRI_STATUS_OK;
                out->x = mx;
                out->y = my;
                out->z = NAN;
                out->has_z = 0;
                out->cov[0] = cxx;
                out->cov[1] = cxy;
                out->cov[3] = cyy;
                cov2_metrics(cxx, cxy, cyy, &out->err_east, &out->err_north, &out->err_horizontal);
                return 1;
            }

            /* Well-separated mirror pair: retain both candidates, leave scan.calculated unknown. */
            out->solved = 0;
            out->dim = 2;
            out->status_code = TRI_STATUS_MIRROR;
            out->mirror_present = 1;
            out->mirror_a_x = ax;
            out->mirror_a_y = ay;
            out->mirror_a_cov[0] = ca00;
            out->mirror_a_cov[1] = ca01;
            out->mirror_a_cov[2] = ca11;
            out->mirror_a_err_e = ea_e;
            out->mirror_a_err_n = ea_n;
            out->mirror_a_err_h = ea_h;

            out->mirror_b_x = bx;
            out->mirror_b_y = by;
            out->mirror_b_cov[0] = cb00;
            out->mirror_b_cov[1] = cb01;
            out->mirror_b_cov[2] = cb11;
            out->mirror_b_err_e = eb_e;
            out->mirror_b_err_n = eb_n;
            out->mirror_b_err_h = eb_h;
            return 0;
        }
    }

    /* Case 3: N >= 3 combined ranges.
     * Decide 3D vs 2D: total range count >= tri_3d_min_ranges AND >= 4 ranged anchors with z
     * AND vertical spread >= tri_3d_min_z_spread_m. */
    {
        int i;
        int n_with_z = 0;
        double min_z = INFINITY, max_z = -INFINITY;
        int want_3d;
        GnResult dist_sol;
        int dist_well_conditioned = 0;
        int anchors_collinear = 0;

        /* Check horizontal anchor collinearity: collinear anchors are mirror-ambiguous from distances alone. */
        {
            double mx = 0.0, my = 0.0;
            double sxx = 0.0, sxy = 0.0, syy = 0.0;
            double tr, disc, lmax, lmin;
            for (i = 0; i < n; i++) {
                mx += out->combined[i].ax;
                my += out->combined[i].ay;
            }
            mx /= (double)n;
            my /= (double)n;
            for (i = 0; i < n; i++) {
                double dx = out->combined[i].ax - mx;
                double dy = out->combined[i].ay - my;
                sxx += dx * dx;
                sxy += dx * dy;
                syy += dy * dy;
            }
            tr = sxx + syy;
            disc = hypot(sxx - syy, 2.0 * sxy);
            lmax = 0.5 * (tr + disc);
            lmin = 0.5 * (tr - disc);
            if (!(lmax > 1e-6) || lmin < 1e-4 * lmax) {
                anchors_collinear = 1;
            }
        }

        for (i = 0; i < n; i++) {
            if (out->combined[i].has_az) {
                n_with_z++;
                if (out->combined[i].az < min_z) min_z = out->combined[i].az;
                if (out->combined[i].az > max_z) max_z = out->combined[i].az;
            }
        }
        want_3d = (n >= settings->tri_3d_min_ranges) &&
                  (n_with_z >= 4) &&
                  ((max_z - min_z) >= settings->tri_3d_min_z_spread_m);

        /* Step 3a: Try distance-only solve FIRST (distance priority over UWB direction). */
        memset(&dist_sol, 0, sizeof(dist_sol));
        if (want_3d) {
            dist_sol = solve_multistart(out->combined, n, 1, 0, settings);
        }
        if (!dist_sol.ok) {
            dist_sol = solve_multistart(out->combined, n, 0, 0, settings);
        }

        if (dist_sol.ok && !anchors_collinear) {
            double ee = 0.0, en = 0.0, eh = 0.0;
            cov2_metrics(dist_sol.cov[0], dist_sol.cov[1], dist_sol.cov[3], &ee, &en, &eh);
            if (isfinite(eh) && eh <= settings->tri_degen_err_m) {
                dist_well_conditioned = 1;
            }
        }

        if (dist_well_conditioned) {
            populate_solution_from_gn(&dist_sol, 0, out);
            return 1;
        }

        /* Step 3b: Degenerate 3+ ranges -> incorporate phone-UWB direction if available. */
        if (has_usable_angles(out->combined, n)) {
            GnResult joint_sol;
            memset(&joint_sol, 0, sizeof(joint_sol));
            if (want_3d) {
                joint_sol = solve_multistart(out->combined, n, 1, 1, settings);
            }
            if (!joint_sol.ok) {
                joint_sol = solve_multistart(out->combined, n, 0, 1, settings);
            }
            if (joint_sol.ok) {
                populate_solution_from_gn(&joint_sol, 1, out);
                return 1;
            }
        }

        /* If no direction was available or angle solve failed, check if distance-only had a non-singular
         * (just high-error) solution. */
        if (dist_sol.ok) {
            populate_solution_from_gn(&dist_sol, 0, out);
            return 1;
        }

        out->status_code = TRI_STATUS_FAILED;
        return 0;
    }
}

/* ---------- Open Mirror List & Cross-Scan Disambiguation ---------- */

void walk_tri_mirrors_reset(TriMirrorState *state) {
    if (state == NULL) return;
    memset(state, 0, sizeof(*state));
}

/* Compute displacement magnitude (frame-independent) between two motion snapshots in same segment. */
static int motion_disp_mag(const TriMotionSnap *m1, const TriMotionSnap *m2, double *mag_out) {
    if (m1->has_ar && m2->has_ar) {
        *mag_out = hypot(m2->ar_tx - m1->ar_tx, m2->ar_tz - m1->ar_tz);
        return 1;
    }
    if (m1->has_steps && m2->has_steps) {
        *mag_out = hypot(m2->steps_x - m1->steps_x, m2->steps_y - m1->steps_y);
        return 1;
    }
    return 0;
}

/* Compute venue-frame displacement (dvx, dvy) and its error sigma from m1 to m2, only when venue north is known.
 * Uses ARCore + SEG_DIRECTION vs true-north steps, picking whichever has smaller error. */
static int motion_venue_delta(
    const TriMotionSnap *m1,
    const TriMotionSnap *m2,
    const TriContext *ctx,
    double *dvx_out,
    double *dvy_out,
    double *err_out,
    int *used_ar_out) {
    int have_ar = 0, have_st = 0;
    double ar_vx = 0.0, ar_vy = 0.0, ar_err = INFINITY;
    double st_vx = 0.0, st_vy = 0.0, st_err = INFINITY;
    double north_sig_rad;

    if (!ctx->has_venue_north) return 0;
    north_sig_rad = deg2rad(ctx->venue_north_sigma_deg >= 0.0 ? ctx->venue_north_sigma_deg : 0.0);

    if (m1->has_ar && m2->has_ar && m2->has_seg_dir && m2->seg_dir_is_true) {
        double dax = m2->ar_tx - m1->ar_tx;
        double day = -(m2->ar_tz - m1->ar_tz);
        double d_ar = hypot(dax, day);
        double dE, dN;
        ar_to_enu(dax, day, m2->seg_dir_rad, &dE, &dN);
        enu_to_venue(dE, dN, ctx->venue_north_deg, &ar_vx, &ar_vy);
        ar_err = fabs(m2->ar_cum_err - m1->ar_cum_err) +
                 d_ar * hypot(m2->seg_dir_err_rad >= 0.0 ? m2->seg_dir_err_rad : 0.0, north_sig_rad);
        have_ar = 1;
    }

    if (m1->has_steps && m2->has_steps && m1->steps_is_true && m2->steps_is_true) {
        double dE = m2->steps_x - m1->steps_x;
        double dN = m2->steps_y - m1->steps_y;
        double d_st = hypot(dE, dN);
        enu_to_venue(dE, dN, ctx->venue_north_deg, &st_vx, &st_vy);
        st_err = fabs(m2->steps_err - m1->steps_err) + d_st * north_sig_rad;
        have_st = 1;
    }

    if (have_ar && (!have_st || ar_err <= st_err)) {
        *dvx_out = ar_vx;
        *dvy_out = ar_vy;
        *err_out = ar_err;
        if (used_ar_out) *used_ar_out = 1;
        return 1;
    }
    if (have_st) {
        *dvx_out = st_vx;
        *dvy_out = st_vy;
        *err_out = st_err;
        if (used_ar_out) *used_ar_out = 0;
        return 1;
    }
    return 0;
}

static void fill_mirror_res(
    const TriPendingMirror *m, int winner, const char *note, TriMirrorResolution *out) {
    memset(out, 0, sizeof(*out));
    out->scan_seq = m->scan_seq;
    out->segment_id = m->segment_id;
    out->winner = winner;
    if (winner == 1) {
        out->x = m->a_x;
        out->y = m->a_y;
        memcpy(out->cov, m->a_cov, sizeof(out->cov));
        out->err_east = m->a_err_e;
        out->err_north = m->a_err_n;
        out->err_horizontal = m->a_err_h;
    } else {
        out->x = m->b_x;
        out->y = m->b_y;
        memcpy(out->cov, m->b_cov, sizeof(out->cov));
        out->err_east = m->b_err_e;
        out->err_north = m->b_err_n;
        out->err_horizontal = m->b_err_h;
    }
    strncpy(out->note, note != NULL ? note : "", sizeof(out->note) - 1);
    out->motion = m->motion;
}

static double eval_point_against_sol_obs(
    double px, double py, double disp_err,
    const TriSolution *sol, const TriSettings *s, int *n_constraints_out) {
    double chi2 = 0.0;
    int nc = 0;
    int i;
    int shared_ref = -1;
    int any_abs = 0;

    for (i = 0; i < sol->n_combined; i++) {
        const TriCombinedDevice *d = &sol->combined[i];
        double pred = 0.0;
        double var = range_variance_at(d, px, py, s->phone_height_m, 0, s, &pred, NULL, NULL, NULL);
        double tot_var = var + disp_err * disp_err;
        double r = pred - d->range_m;
        chi2 += (r * r) / tot_var;
        nc++;
        if (d->has_abs_bearing) any_abs = 1;
        if (shared_ref < 0 && d->has_shared_bearing) shared_ref = i;
    }

    if (s->uwb_angle_weight > 0.0) {
        for (i = 0; i < sol->n_combined; i++) {
            const TriCombinedDevice *d = &sol->combined[i];
            double dx, dy, dh, e_theta, r_scale, denom;
            if (!d->has_abs_bearing) continue;
            dx = d->ax - px;
            dy = d->ay - py;
            dh = hypot(dx, dy);
            if (dh < 1e-3) continue;
            e_theta = wrap_pi(atan2(dx, dy) - d->abs_bearing_rad);
            r_scale = d->range_m > 0.1 ? d->range_m : dh;
            denom = (r_scale * d->abs_sigma_theta) * (r_scale * d->abs_sigma_theta) +
                    d->sigma_h * d->sigma_h + disp_err * disp_err;
            chi2 += s->uwb_angle_weight * (e_theta * r_scale) * (e_theta * r_scale) / fmax(denom, 1e-6);
            nc++;
        }
        if (!any_abs && shared_ref >= 0) {
            const TriCombinedDevice *d0 = &sol->combined[shared_ref];
            double dx0 = d0->ax - px, dy0 = d0->ay - py;
            double dh0 = hypot(dx0, dy0);
            if (dh0 >= 1e-3) {
                double beta0 = atan2(dx0, dy0);
                double r0 = d0->range_m > 0.1 ? d0->range_m : dh0;
                for (i = shared_ref + 1; i < sol->n_combined; i++) {
                    const TriCombinedDevice *di = &sol->combined[i];
                    double dxi = di->ax - px, dyi = di->ay - py;
                    double dhi = hypot(dxi, dyi);
                    double ri, e_diff, var_rad;
                    if (!di->has_shared_bearing || dhi < 1e-3) continue;
                    ri = di->range_m > 0.1 ? di->range_m : dhi;
                    e_diff = wrap_pi(wrap_pi(atan2(dxi, dyi) - beta0) - wrap_pi(di->shared_bearing_rad - d0->shared_bearing_rad));
                    var_rad = d0->shared_az_sigma * d0->shared_az_sigma +
                              di->shared_az_sigma * di->shared_az_sigma +
                              (d0->sigma_h / r0) * (d0->sigma_h / r0) +
                              (di->sigma_h / ri) * (di->sigma_h / ri) +
                              (disp_err / fmin(r0, ri)) * (disp_err / fmin(r0, ri));
                    chi2 += s->uwb_angle_weight * (e_diff * e_diff) / fmax(var_rad, 1e-8);
                    nc++;
                }
            }
        }
    }

    *n_constraints_out = nc;
    return chi2;
}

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
    TriMirrorResolution *cur_resolved_out) {
    int n_res = 0;
    int i;
    int cur_resolved = 0;

    if (cur_resolved_out != NULL) memset(cur_resolved_out, 0, sizeof(*cur_resolved_out));
    if (state == NULL || sol == NULL || motion == NULL || ctx == NULL || settings == NULL) return 0;

    for (i = 0; i < state->count; i++) {
        TriPendingMirror *m = &state->items[i];
        double disp_mag = 0.0;
        int have_mag;
        double dvx = 0.0, dvy = 0.0, disp_err = 0.0;
        int have_dv = 0;
        int used_ar = 0;
        double sep;
        int winner = 0;
        const char *note = "";

        if (!m->active) continue;
        if (m->segment_id != segment_id) {
            m->active = 0;
            continue;
        }

        have_mag = motion_disp_mag(&m->motion, motion, &disp_mag);
        if (have_mag && disp_mag > settings->tri_mirror_motion_max_m) {
            m->active = 0;
            continue;
        }

        sep = hypot(m->a_x - m->b_x, m->a_y - m->b_y);
        have_dv = motion_venue_delta(&m->motion, motion, ctx, &dvx, &dvy, &disp_err, &used_ar);

        /* Method 1: Current scan has a solved position (e.g., 3rd range or UWB angle). */
        if (sol->solved && (have_dv || (!have_mag || disp_mag < 0.35 * sep))) {
            double shift_x = have_dv ? dvx : 0.0;
            double shift_y = have_dv ? dvy : 0.0;
            double d_err = have_dv ? disp_err : (have_mag ? disp_mag : 0.0);
            double da = hypot(sol->x - (m->a_x + shift_x), sol->y - (m->a_y + shift_y));
            double db = hypot(sol->x - (m->b_x + shift_x), sol->y - (m->b_y + shift_y));
            double tol = hypot(sol->err_horizontal, d_err) + fmax(m->a_err_h, m->b_err_h);
            double min_d = fmin(da, db);
            double max_d = fmax(da, db);
            if (min_d <= settings->outlier_sigma * fmax(tol, 0.25) &&
                (max_d - min_d) > fmax(0.5, 1.5 * tol)) {
                winner = (da < db) ? 1 : 2;
                note = have_dv ? (used_ar ? "solved_arcore_motion" : "solved_steps_motion") : "later_solved_fix";
            }
        }

        /* Method 2: Current scan has raw combined ranges or shared-frame angles that discriminate branches. */
        if (winner == 0 && sol->n_combined > 0 && (have_dv || (!have_mag || disp_mag < 0.35 * sep))) {
            double shift_x = have_dv ? dvx : 0.0;
            double shift_y = have_dv ? dvy : 0.0;
            double d_err = have_dv ? disp_err : (have_mag ? disp_mag : 0.0);
            int nc_a = 0, nc_b = 0;
            double ca = eval_point_against_sol_obs(m->a_x + shift_x, m->a_y + shift_y, d_err, sol, settings, &nc_a);
            double cb = eval_point_against_sol_obs(m->b_x + shift_x, m->b_y + shift_y, d_err, sol, settings, &nc_b);
            if (nc_a > 0 && nc_b > 0) {
                double min_c = fmin(ca, cb);
                double max_c = fmax(ca, cb);
                double limit = settings->outlier_sigma * settings->outlier_sigma * (double)nc_a + 2.0;
                if (min_c <= limit && (max_c - min_c) >= 4.0) {
                    winner = (ca < cb) ? 1 : 2;
                    note = have_dv ? (used_ar ? "range_arcore_motion" : "range_steps_motion") : "later_range_or_angle";
                }
            }
        }

        /* Method 3: Both scans are 2-range mirrors, resolved by venue-frame motion! */
        if (winner == 0 && sol->mirror_present && have_dv && hypot(dvx, dvy) > 0.25) {
            double err_aa = hypot(sol->mirror_a_x - (m->a_x + dvx), sol->mirror_a_y - (m->a_y + dvy));
            double err_ab = hypot(sol->mirror_b_x - (m->a_x + dvx), sol->mirror_b_y - (m->a_y + dvy));
            double err_ba = hypot(sol->mirror_a_x - (m->b_x + dvx), sol->mirror_a_y - (m->b_y + dvy));
            double err_bb = hypot(sol->mirror_b_x - (m->b_x + dvx), sol->mirror_b_y - (m->b_y + dvy));
            double best_a = fmin(err_aa, err_ab);
            double best_b = fmin(err_ba, err_bb);
            double tol = disp_err + fmax(m->a_err_h, m->b_err_h) + fmax(sol->mirror_a_err_h, sol->mirror_b_err_h);
            double win_err = fmin(best_a, best_b);
            double lose_err = fmax(best_a, best_b);
            if (win_err <= settings->outlier_sigma * fmax(tol, 0.25) &&
                (lose_err - win_err) > fmax(0.5, 1.5 * tol)) {
                int cur_win;
                winner = (best_a < best_b) ? 1 : 2;
                cur_win = (winner == 1) ? ((err_aa <= err_ab) ? 1 : 2) : ((err_ba <= err_bb) ? 1 : 2);
                note = used_ar ? "venue_motion_arcore" : "venue_motion_steps";
                if (!cur_resolved && cur_resolved_out != NULL) {
                    TriPendingMirror cur_tmp;
                    memset(&cur_tmp, 0, sizeof(cur_tmp));
                    cur_tmp.scan_seq = scan_seq;
                    cur_tmp.segment_id = segment_id;
                    cur_tmp.a_x = sol->mirror_a_x;
                    cur_tmp.a_y = sol->mirror_a_y;
                    memcpy(cur_tmp.a_cov, sol->mirror_a_cov, sizeof(cur_tmp.a_cov));
                    cur_tmp.a_err_e = sol->mirror_a_err_e;
                    cur_tmp.a_err_n = sol->mirror_a_err_n;
                    cur_tmp.a_err_h = sol->mirror_a_err_h;
                    cur_tmp.b_x = sol->mirror_b_x;
                    cur_tmp.b_y = sol->mirror_b_y;
                    memcpy(cur_tmp.b_cov, sol->mirror_b_cov, sizeof(cur_tmp.b_cov));
                    cur_tmp.b_err_e = sol->mirror_b_err_e;
                    cur_tmp.b_err_n = sol->mirror_b_err_n;
                    cur_tmp.b_err_h = sol->mirror_b_err_h;
                    cur_tmp.motion = *motion;
                    fill_mirror_res(&cur_tmp, cur_win, note, cur_resolved_out);
                    cur_resolved = 1;
                }
            }
        }

        if (winner != 0) {
            if (resolutions != NULL && n_res < max_resolutions) {
                fill_mirror_res(m, winner, note, &resolutions[n_res]);
                n_res++;
            }
            m->active = 0;
        }
    }

    /* Compact inactive entries. */
    {
        int dst = 0;
        for (i = 0; i < state->count; i++) {
            if (state->items[i].active) {
                if (dst != i) state->items[dst] = state->items[i];
                dst++;
            }
        }
        state->count = dst;
    }

    /* Enqueue current scan if it is still an unresolved 2-range mirror. */
    if (sol->mirror_present && !cur_resolved) {
        TriPendingMirror *slot;
        if (state->count >= TRI_MAX_MIRRORS) {
            memmove(&state->items[0], &state->items[1], (TRI_MAX_MIRRORS - 1) * sizeof(TriPendingMirror));
            state->count = TRI_MAX_MIRRORS - 1;
        }
        slot = &state->items[state->count++];
        memset(slot, 0, sizeof(*slot));
        slot->active = 1;
        slot->scan_seq = scan_seq;
        slot->segment_id = segment_id;
        slot->t_s = t_s;
        slot->a_x = sol->mirror_a_x;
        slot->a_y = sol->mirror_a_y;
        memcpy(slot->a_cov, sol->mirror_a_cov, sizeof(slot->a_cov));
        slot->a_err_e = sol->mirror_a_err_e;
        slot->a_err_n = sol->mirror_a_err_n;
        slot->a_err_h = sol->mirror_a_err_h;
        slot->b_x = sol->mirror_b_x;
        slot->b_y = sol->mirror_b_y;
        memcpy(slot->b_cov, sol->mirror_b_cov, sizeof(slot->b_cov));
        slot->b_err_e = sol->mirror_b_err_e;
        slot->b_err_n = sol->mirror_b_err_n;
        slot->b_err_h = sol->mirror_b_err_h;
        slot->motion = *motion;
    }

    return n_res;
}

/* ---------- segment_start.calculated Projection & 1000 m Fill ---------- */

static void project_calc_core(
    double x, double y, int has_z, double z,
    double err_e, double err_n, int has_err_up, double err_up, double err_h,
    const TriMotionSnap *motion,
    const TriContext *ctx,
    double fill_accuracy_m,
    TriSegProjection *out) {
    double north_sig_rad;
    memset(out, 0, sizeof(*out));
    out->x = NAN;
    out->y = NAN;
    out->z = NAN;
    out->err_east = NAN;
    out->err_north = NAN;
    out->err_up = NAN;
    out->err_horizontal = NAN;
    out->projection_err = NAN;
    out->total_err = NAN;

    if (!isfinite(x) || !isfinite(y) || !isfinite(err_h) || err_h < 0.0) return;

    north_sig_rad = ctx != NULL && ctx->has_venue_north
        ? deg2rad(ctx->venue_north_sigma_deg >= 0.0 ? ctx->venue_north_sigma_deg : 0.0)
        : 0.0;

    /* 1. Identity at segment origin (tx == 0 && tz == 0). */
    if (motion != NULL && motion->has_ar && hypot(motion->ar_tx, motion->ar_tz) < 1e-6) {
        double proj = (isfinite(motion->ar_cum_err) && motion->ar_cum_err >= 0.0) ? motion->ar_cum_err : 0.0;
        out->valid = 1;
        out->is_fill = 0;
        out->x = x;
        out->y = y;
        out->has_z = has_z;
        out->z = has_z ? z : NAN;
        out->err_east = err_e;
        out->err_north = err_n;
        out->has_err_up = has_err_up;
        out->err_up = has_err_up ? err_up : NAN;
        out->err_horizontal = err_h;
        out->has_projection_err = 1;
        out->projection_err = proj;
        out->total_err = err_h + proj;
        return;
    }

    /* 2. ARCore + SEG_DIRECTION + known venue north. */
    if (motion != NULL && ctx != NULL &&
        motion->has_ar && motion->has_seg_dir && motion->seg_dir_is_true && ctx->has_venue_north) {
        double dE = 0.0, dN = 0.0, dVx = 0.0, dVy = 0.0;
        double dist = hypot(motion->ar_tx, motion->ar_tz);
        double dir_err = (isfinite(motion->seg_dir_err_rad) && motion->seg_dir_err_rad >= 0.0)
            ? motion->seg_dir_err_rad : 0.0;
        double cum = (isfinite(motion->ar_cum_err) && motion->ar_cum_err >= 0.0) ? motion->ar_cum_err : 0.0;
        double proj = cum + dist * hypot(dir_err, north_sig_rad);

        ar_to_enu(motion->ar_tx, -motion->ar_tz, motion->seg_dir_rad, &dE, &dN);
        enu_to_venue(dE, dN, ctx->venue_north_deg, &dVx, &dVy);

        out->valid = 1;
        out->is_fill = 0;
        out->x = x - dVx;
        out->y = y - dVy;
        out->has_z = has_z;
        out->z = has_z ? (z - motion->ar_ty) : NAN;
        out->err_east = err_e;
        out->err_north = err_n;
        out->has_err_up = has_err_up;
        out->err_up = has_err_up ? err_up : NAN;
        out->err_horizontal = err_h;
        out->has_projection_err = 1;
        out->projection_err = proj;
        out->total_err = err_h + proj;
        return;
    }

    /* 3. Steps fallback (before SEG_DIRECTION exists, when venue north is known and steps are true-north). */
    if (motion != NULL && ctx != NULL &&
        motion->has_steps && motion->steps_is_true && ctx->has_venue_north) {
        double dVx = 0.0, dVy = 0.0;
        double st_err = (isfinite(motion->steps_err) && motion->steps_err >= 0.0) ? motion->steps_err : 0.0;
        double dist = (isfinite(motion->steps_dist_since_open) && motion->steps_dist_since_open >= 0.0)
            ? motion->steps_dist_since_open
            : hypot(motion->steps_dx, motion->steps_dy);
        double proj = st_err + dist * north_sig_rad;

        enu_to_venue(motion->steps_dx, motion->steps_dy, ctx->venue_north_deg, &dVx, &dVy);

        out->valid = 1;
        out->is_fill = 0;
        out->x = x - dVx;
        out->y = y - dVy;
        out->has_z = has_z;
        out->z = has_z ? z : NAN;
        out->err_east = err_e;
        out->err_north = err_n;
        out->has_err_up = has_err_up;
        out->err_up = has_err_up ? err_up : NAN;
        out->err_horizontal = err_h;
        out->has_projection_err = 1;
        out->projection_err = proj;
        out->total_err = err_h + proj;
        return;
    }

    /* 3b. Undisplaced steps at segment open (0 displacement even when venue north unknown). */
    if (motion != NULL && !motion->has_ar && motion->has_steps &&
        hypot(motion->steps_dx, motion->steps_dy) < 1e-6 &&
        motion->steps_dist_since_open < 1e-6) {
        double st_err = (isfinite(motion->steps_err) && motion->steps_err >= 0.0) ? motion->steps_err : 0.0;
        out->valid = 1;
        out->is_fill = 0;
        out->x = x;
        out->y = y;
        out->has_z = has_z;
        out->z = has_z ? z : NAN;
        out->err_east = err_e;
        out->err_north = err_n;
        out->has_err_up = has_err_up;
        out->err_up = has_err_up ? err_up : NAN;
        out->err_horizontal = err_h;
        out->has_projection_err = 1;
        out->projection_err = st_err;
        out->total_err = err_h + st_err;
        return;
    }

    /* 4. 1000 m fill: x, y, projection_err unknown sentinels, err_horizontal = fill_accuracy_m (1000 m). */
    out->valid = 1;
    out->is_fill = 1;
    out->err_horizontal = fill_accuracy_m;
    out->has_projection_err = 0;
    out->projection_err = NAN;
    out->total_err = fill_accuracy_m;
}

void walk_tri_project_segment_start(
    const TriSolution *sol,
    const TriMotionSnap *motion,
    const TriContext *ctx,
    double fill_accuracy_m,
    TriSegProjection *out) {
    if (out == NULL) return;
    memset(out, 0, sizeof(*out));
    if (sol == NULL || !sol->solved) return;
    project_calc_core(
        sol->x, sol->y, sol->has_z, sol->z,
        sol->err_east, sol->err_north, sol->has_err_up, sol->err_up, sol->err_horizontal,
        motion, ctx, fill_accuracy_m, out);
}

void walk_tri_project_mirror_segment_start(
    const TriMirrorResolution *res,
    const TriContext *ctx,
    double fill_accuracy_m,
    TriSegProjection *out) {
    if (out == NULL) return;
    memset(out, 0, sizeof(*out));
    if (res == NULL || res->winner == 0) return;
    project_calc_core(
        res->x, res->y, 0, NAN,
        res->err_east, res->err_north, 0, NAN, res->err_horizontal,
        &res->motion, ctx, fill_accuracy_m, out);
}

int walk_tri_update_segment_calculated(
    Walk *w,
    uint32_t segment_id,
    TriSegCalcState *state,
    const TriSegProjection *cand) {
    double packed[SEG_PACKED];
    int i;
    int replace = 0;
    int rc;

    if (w == NULL || state == NULL || cand == NULL || !cand->valid) return 0;

    if (!state->has_stored) {
        replace = 1;
    } else if (state->stored_is_fill) {
        /* A real estimate always replaces a 1000 m fill; another fill does not. */
        replace = !cand->is_fill;
    } else if (cand->is_fill) {
        /* A 1000 m fill never replaces a stored real estimate. */
        replace = 0;
    } else {
        replace = (isfinite(cand->total_err) && cand->total_err < state->stored_total);
    }

    if (!replace) return 0;

    for (i = 0; i < SEG_PACKED; i++) packed[i] = NAN;
    if (!cand->is_fill) {
        packed[0] = cand->x;
        packed[1] = cand->y;
        packed[2] = cand->has_z ? cand->z : NAN;
        packed[3] = cand->err_east;
        packed[4] = cand->err_north;
        packed[5] = cand->has_err_up ? cand->err_up : NAN;
        packed[6] = cand->err_horizontal;
        packed[7] = cand->has_projection_err ? cand->projection_err : NAN;
    } else {
        packed[6] = cand->err_horizontal;
    }

    rc = walk_update_segment_packed(w, segment_id, 5, packed, SEG_PACKED);
    if (rc != WALK_OK) return -rc;

    state->has_stored = 1;
    state->stored_is_fill = cand->is_fill;
    state->stored_total = cand->total_err;
    return 1;
}

int walk_tri_gps_tie_cov(const TriGpsTie *gps, double cov_gps[3]) {
    double row_s, res_s, var_iso;
    double dx, dy, sn_rad, sn2;
    if (gps == NULL || cov_gps == NULL || !gps->valid) return 0;
    if (!isfinite(gps->x) || !isfinite(gps->y)) return 0;
    if (!isfinite(gps->fix_sigma_m) || !(gps->fix_sigma_m > 0.0)) return 0;
    if (!isfinite(gps->tie_center_x) || !isfinite(gps->tie_center_y)) return 0;

    row_s = (isfinite(gps->tie_row_sigma_m) && gps->tie_row_sigma_m > 0.0) ? gps->tie_row_sigma_m : 0.0;
    res_s = (isfinite(gps->tie_residual_m) && gps->tie_residual_m > 0.0) ? gps->tie_residual_m : 0.0;
    var_iso = gps->fix_sigma_m * gps->fix_sigma_m + row_s * row_s + res_s * res_s;

    dx = gps->x - gps->tie_center_x;
    dy = gps->y - gps->tie_center_y;
    sn_rad = (isfinite(gps->north_sigma_deg) && gps->north_sigma_deg > 0.0) ? deg2rad(gps->north_sigma_deg) : 0.0;
    sn2 = sn_rad * sn_rad;

    /* Always include tangential rotation uncertainty r_tie * sigma_north around the tie center. */
    cov_gps[0] = var_iso + sn2 * dy * dy;
    cov_gps[1] = -sn2 * dx * dy;
    cov_gps[2] = var_iso + sn2 * dx * dx;
    return isfinite(cov_gps[0]) && isfinite(cov_gps[1]) && isfinite(cov_gps[2]);
}

int walk_tri_fuse_gps(TriSolution *sol, const TriGpsTie *gps, double outlier_sigma) {
    double cov_gps[3];
    double rx, ry;
    double c00, c01, c11;
    double s00, s01, s11;
    double si00, si01, si11;
    double d2, maha;
    double k00, k01, k10, k11;
    double fx, fy, p00, p01, p11;

    if (sol == NULL) return 0;
    sol->gps_outcome = TRI_GPS_NONE;
    sol->gps_fused = 0;
    sol->gps_mahalanobis = NAN;
    sol->gps_outlier_sigma = NAN;

    if (!sol->solved || gps == NULL || !gps->valid) return 0;
    if (!isfinite(outlier_sigma) || !(outlier_sigma > 0.0)) return 0;
    if (!walk_tri_gps_tie_cov(gps, cov_gps)) return 0;

    c00 = sol->cov[0];
    c01 = sol->cov[1];
    c11 = sol->cov[3];
    s00 = c00 + cov_gps[0];
    s01 = c01 + cov_gps[1];
    s11 = c11 + cov_gps[2];
    if (!invert_sym_2x2(s00, s01, s11, &si00, &si01, &si11)) return 0;

    rx = gps->x - sol->x;
    ry = gps->y - sol->y;
    d2 = rx * (si00 * rx + si01 * ry) + ry * (si01 * rx + si11 * ry);
    if (!isfinite(d2)) return 0;
    if (d2 < 0.0) d2 = 0.0;
    maha = sqrt(d2);

    sol->gps_mahalanobis = maha;
    sol->gps_outlier_sigma = outlier_sigma;

    if (maha > outlier_sigma) {
        sol->gps_outcome = TRI_GPS_REJECTED;
        sol->gps_fused = 0;
        return 0;
    }

    /* Inverse-variance fusion: P_fused = (P_tri^-1 + P_gps^-1)^-1 = (I - K) * P_tri, K = P_tri * S^-1. */
    k00 = c00 * si00 + c01 * si01;
    k01 = c00 * si01 + c01 * si11;
    k10 = c01 * si00 + c11 * si01;
    k11 = c01 * si01 + c11 * si11;

    fx = sol->x + k00 * rx + k01 * ry;
    fy = sol->y + k10 * rx + k11 * ry;
    p00 = (1.0 - k00) * c00 - k01 * c01;
    p01 = 0.5 * (((1.0 - k00) * c01 - k01 * c11) + (-k10 * c00 + (1.0 - k11) * c01));
    p11 = -k10 * c01 + (1.0 - k11) * c11;
    if (!isfinite(fx) || !isfinite(fy) || !isfinite(p00) || !isfinite(p01) || !isfinite(p11) ||
        p00 < 0.0 || p11 < 0.0) {
        sol->gps_outcome = TRI_GPS_NONE;
        sol->gps_fused = 0;
        return 0;
    }

    if (sol->dim == 3 && sol->has_z && isfinite(sol->z)) {
        double cxz = sol->cov[2];
        double cyz = sol->cov[4];
        double czz = sol->cov[5];
        double kz0 = cxz * si00 + cyz * si01;
        double kz1 = cxz * si01 + cyz * si11;
        double fz = sol->z + kz0 * rx + kz1 * ry;
        double pxz = cxz - (kz0 * c00 + kz1 * c01);
        double pyz = cyz - (kz0 * c01 + kz1 * c11);
        double pzz = czz - (kz0 * cxz + kz1 * cyz);
        if (isfinite(fz) && isfinite(pxz) && isfinite(pyz) && isfinite(pzz)) {
            if (pzz < 0.0) pzz = 0.0;
            sol->z = fz;
            sol->cov[2] = pxz;
            sol->cov[4] = pyz;
            sol->cov[5] = pzz;
            sol->err_up = sqrt(pzz);
        }
    }

    sol->x = fx;
    sol->y = fy;
    sol->cov[0] = p00;
    sol->cov[1] = p01;
    sol->cov[3] = p11;
    cov2_metrics(p00, p01, p11, &sol->err_east, &sol->err_north, &sol->err_horizontal);
    sol->gps_outcome = TRI_GPS_FUSED;
    sol->gps_fused = 1;
    return 1;
}
