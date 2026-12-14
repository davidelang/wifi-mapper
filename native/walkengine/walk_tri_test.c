#include "walk_bag.h"
#include "walk_engine.h"
#include "walk_tri.h"

#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#ifndef M_PI
#define M_PI 3.14159265358979323846
#endif

static int failures = 0;

static void expect(int cond, const char *msg) {
    if (!cond) {
        fprintf(stderr, "FAIL: %s\n", msg);
        failures++;
    }
}

static TriSettings explicit_settings(void) {
    TriSettings s;
    memset(&s, 0, sizeof(s));
    s.outlier_sigma = 3.0;
    s.unknown_z_m = 0.0;
    s.rtt_max_stddev_m = 2.0;
    s.rtt_min_successes = 1;
    s.rtt_max_m = 40.0;
    s.uwb_max_error_m = 1.0;
    s.uwb_min_count = 3;
    s.uwb_off_axis_deg = 60.0;
    s.uwb_angle_weight = 1.0;
    s.uwb_module_offset_m = 0.0;
    s.uwb_module_offset_sigma_m = 0.0;
    s.uwb_phone_offset_m = 0.0;
    s.uwb_phone_offset_sigma_m = 0.0;
    s.rtt_offset_m = 0.0;
    s.rtt_offset_sigma_m = 0.0;
    s.phone_height_m = 1.2;
    s.phone_height_sigma_m = 0.3;
    s.tri_degen_err_m = 15.0;
    s.uwb_angle_sigma_deg = 10.0;
    s.rtt_noise_floor_m = 0.2;
    s.uwb_phone_noise_floor_m = 0.1;
    s.uwb_module_noise_floor_m = 0.1;
    s.tri_drift_slope_sigma = 3.0;
    s.tri_3d_min_ranges = 4;
    s.tri_3d_min_z_spread_m = 1.0;
    s.tri_mirror_motion_max_m = 20.0;
    s.field_ut_min = 25.0;
    s.field_ut_max = 65.0;
    return s;
}

static TriSample make_rtt(const char *id, double ax, double ay, double dist, double std) {
    TriSample sp;
    memset(&sp, 0, sizeof(sp));
    strncpy(sp.device_id, id, sizeof(sp.device_id) - 1);
    sp.kind = TRI_KIND_RTT;
    sp.has_anchor = 1;
    sp.ax = ax;
    sp.ay = ay;
    sp.distance_m = dist;
    sp.stddev_m = std;
    sp.rtt_status = 1;
    sp.rtt_attempts = 4;
    sp.rtt_successes = 4;
    return sp;
}

static TriSample make_uwb_phone(
    const char *id, double t_s, double ax, double ay, double dist,
    int has_az, double az_deg, int has_el, double el_deg,
    double qx, double qy, double qz, double qw, double field_ut) {
    TriSample sp;
    memset(&sp, 0, sizeof(sp));
    strncpy(sp.device_id, id, sizeof(sp.device_id) - 1);
    sp.kind = TRI_KIND_UWB_PHONE;
    sp.t_s = t_s;
    sp.has_anchor = 1;
    sp.ax = ax;
    sp.ay = ay;
    sp.distance_m = dist;
    sp.stddev_m = 0.1;
    sp.has_azimuth = has_az;
    sp.azimuth_deg = az_deg;
    sp.has_elevation = has_el;
    sp.elevation_deg = el_deg;
    sp.has_orient_q = 1;
    sp.qx = qx;
    sp.qy = qy;
    sp.qz = qz;
    sp.qw = qw;
    sp.orient_is_true = 1;
    sp.att_source = TRI_ATT_ORIENT_Q;
    sp.has_field_ut = 1;
    sp.field_ut = field_ut;
    return sp;
}

static TriSample make_ebyte(const char *id, double t_s, double ax, double ay, double dist, int qual, int stale, int buffered) {
    TriSample sp;
    memset(&sp, 0, sizeof(sp));
    strncpy(sp.device_id, id, sizeof(sp.device_id) - 1);
    sp.kind = TRI_KIND_UWB_MODULE;
    sp.t_s = t_s;
    sp.has_anchor = 1;
    sp.ax = ax;
    sp.ay = ay;
    sp.distance_m = dist;
    sp.ebyte_qual = qual;
    sp.ebyte_stale = stale;
    sp.ebyte_buffered = buffered;
    return sp;
}

/* 1. 3-anchor recovery (mixed RTT + phone UWB + Ebyte). */
static void test_3_anchor_recovery(void) {
    TriSettings s = explicit_settings();
    TriContext ctx;
    TriSample samples[12];
    TriSolution sol;
    int n = 0, k;
    double tx = 4.2, ty = 3.7;
    memset(&ctx, 0, sizeof(ctx));

    samples[n++] = make_rtt("ap1", 0.0, 0.0, hypot(tx - 0.0, ty - 0.0), 0.25);
    for (k = 0; k < 3; k++) {
        samples[n++] = make_uwb_phone(
            "phone1", (double)k * 0.2, 10.0, 0.0, hypot(tx - 10.0, ty - 0.0),
            0, 0.0, 0, 0.0, 0, 0, 0, 1, 45.0);
    }
    for (k = 0; k < 3; k++) {
        samples[n++] = make_ebyte("mod1", (double)k * 0.2, 2.0, 11.0, hypot(tx - 2.0, ty - 11.0), TRI_EBYTE_OK, 0, 1);
    }

    expect(walk_tri_solve(samples, n, &s, &ctx, &sol) == 1, "3-anchor mixed solve succeeds");
    expect(sol.solved == 1 && sol.dim == 2, "3-anchor 2D solved");
    expect(fabs(sol.x - tx) < 0.02 && fabs(sol.y - ty) < 0.02, "3-anchor recovers true position");
    expect(sol.err_horizontal > 0.0 && isfinite(sol.err_horizontal), "3-anchor has positive finite err_horizontal");
    expect(sol.err_horizontal + 1e-12 >= fmax(sol.err_east, sol.err_north), "err_horizontal >= max(err_east, err_north)");
}

/* 2. 2-anchor exact circle intersections + midpoint collapse. */
static void test_2_anchor_mirrors_and_collapse(void) {
    TriSettings s = explicit_settings();
    TriContext ctx;
    TriSample samples[2];
    TriSolution sol;
    memset(&ctx, 0, sizeof(ctx));

    /* Well-separated intersections: anchors (0,0) and (10,0), r1=r2=sqrt(25+16)=sqrt(41) -> (5,+4) and (5,-4). */
    samples[0] = make_rtt("a1", 0.0, 0.0, sqrt(41.0), 0.2);
    samples[1] = make_rtt("a2", 10.0, 0.0, sqrt(41.0), 0.2);
    expect(walk_tri_solve(samples, 2, &s, &ctx, &sol) == 0, "well-separated 2-anchor stays unresolved");
    expect(sol.solved == 0 && sol.mirror_present == 1, "mirror_present set for 2-anchor pair");
    expect(sol.status_code == TRI_STATUS_MIRROR, "mirror status code");
    {
        int match_ab = fabs(sol.mirror_a_x - 5.0) < 0.02 && fabs(sol.mirror_a_y - 4.0) < 0.02 &&
                       fabs(sol.mirror_b_x - 5.0) < 0.02 && fabs(sol.mirror_b_y + 4.0) < 0.02;
        int match_ba = fabs(sol.mirror_a_x - 5.0) < 0.02 && fabs(sol.mirror_a_y + 4.0) < 0.02 &&
                       fabs(sol.mirror_b_x - 5.0) < 0.02 && fabs(sol.mirror_b_y - 4.0) < 0.02;
        expect(match_ab || match_ba, "2-anchor recovers both exact circle intersections");
    }

    /* Near-tangent intersections: anchors (0,0) and (10,0), r1=r2=sqrt(25 + 0.04) -> (5, ±0.2), sep=0.4 << err_a+err_b. */
    samples[0] = make_rtt("a1", 0.0, 0.0, sqrt(25.04), 0.25);
    samples[1] = make_rtt("a2", 10.0, 0.0, sqrt(25.04), 0.25);
    expect(walk_tri_solve(samples, 2, &s, &ctx, &sol) == 1, "near-tangent 2-anchor collapses to midpoint");
    expect(sol.solved == 1 && sol.mirror_present == 0, "collapsed midpoint is solved and not mirror");
    expect(fabs(sol.x - 5.0) < 0.05 && fabs(sol.y - 0.0) < 0.05, "collapsed midpoint is at (5,0)");
    expect(sol.err_horizontal > 0.2 && sol.err_horizontal < 10.0, "collapsed midpoint has realistic positive error");
}

/* 3. 1 range + bearing incl. azimuth-only and gating. */
static void test_1_range_plus_bearing(void) {
    TriSettings s = explicit_settings();
    TriContext ctx;
    TriSample samples[3];
    TriSolution sol;
    int k;

    /* Venue north = 0 deg (+y is true north, +x is east). Anchor at (6, 8), walker at (0, 0).
     * Bearing from walker to anchor is atan2(6, 8) = 36.8699 deg clockwise from north.
     * Phone upright facing north (q = +90 deg about +X: back camera -Z -> +Y north, top +Y -> +Z up),
     * azimuth-only (has_el = 0) = +36.8699 deg. */
    const double q_up = sqrt(0.5);
    memset(&ctx, 0, sizeof(ctx));
    ctx.has_venue_north = 1;
    ctx.venue_north_deg = 0.0;
    ctx.venue_north_sigma_deg = 2.0;
    ctx.has_declination = 1;

    for (k = 0; k < 3; k++) {
        samples[k] = make_uwb_phone(
            "uwb1", (double)k * 0.1, 6.0, 8.0, 10.0,
            1, atan2(6.0, 8.0) * 180.0 / M_PI,
            0, 0.0, /* azimuth-only! */
            q_up, 0.0, 0.0, q_up, 48.0);
    }
    expect(walk_tri_solve(samples, 3, &s, &ctx, &sol) == 1, "1 range + azimuth-only bearing solves");
    expect(sol.used_direction == 1, "1 range uses UWB direction");
    expect(fabs(sol.x - 0.0) < 0.05 && fabs(sol.y - 0.0) < 0.05, "1 range + azimuth-only recovers (0,0)");

    /* Upright phone facing East (90 deg CW around world +Z from upright-North):
     * q = q_yaw(-90 deg about Z) * q_upright(+90 deg about X) = (0.5, -0.5, -0.5, 0.5).
     * Anchor due East at (10, 0), az = 0 -> must match TRI_ATT_HEADING(heading = +pi/2, az = 0). */
    {
        TriSolution sol_q, sol_h;
        for (k = 0; k < 3; k++) {
            samples[k] = make_uwb_phone(
                "uwb_e", (double)k * 0.1, 10.0, 0.0, 10.0,
                1, 0.0, 1, 0.0,
                0.5, -0.5, -0.5, 0.5, 48.0);
        }
        expect(walk_tri_solve(samples, 3, &s, &ctx, &sol_q) == 1, "upright East orient_q solves");
        expect(fabs(sol_q.x - 0.0) < 0.05 && fabs(sol_q.y - 0.0) < 0.05, "upright East orient_q recovers (0,0)");
        for (k = 0; k < 3; k++) {
            samples[k].has_orient_q = 0;
            samples[k].has_heading = 1;
            samples[k].heading_rad = M_PI * 0.5;
            samples[k].heading_is_true = 1;
            samples[k].att_source = TRI_ATT_HEADING;
        }
        expect(walk_tri_solve(samples, 3, &s, &ctx, &sol_h) == 1, "upright East heading fallback solves");
        expect(fabs(sol_q.x - sol_h.x) < 1e-6 && fabs(sol_q.y - sol_h.y) < 1e-6,
               "upright orient_q agrees with TRI_ATT_HEADING");
    }

    /* Restore upright-North samples for gating checks. */
    for (k = 0; k < 3; k++) {
        samples[k] = make_uwb_phone(
            "uwb1", (double)k * 0.1, 6.0, 8.0, 10.0,
            1, atan2(6.0, 8.0) * 180.0 / M_PI,
            0, 0.0,
            q_up, 0.0, 0.0, q_up, 48.0);
    }

    /* Bad magnetometer field_ut (outside 25..65) must reject absolute bearing -> unsolved. */
    for (k = 0; k < 3; k++) samples[k].field_ut = 95.0;
    expect(walk_tri_solve(samples, 3, &s, &ctx, &sol) == 0, "bad field_ut gates out absolute bearing");

    /* Off-axis azimuth (> 60 deg) must be dropped -> unsolved. */
    for (k = 0; k < 3; k++) {
        samples[k].field_ut = 48.0;
        samples[k].azimuth_deg = 70.0;
    }
    expect(walk_tri_solve(samples, 3, &s, &ctx, &sol) == 0, "off-axis azimuth rejected");
}

/* 4. Distance priority over UWB direction for >= 3 well-conditioned ranges, and fallback on collinear 3. */
static void test_distance_priority_over_angle(void) {
    TriSettings s = explicit_settings();
    TriContext ctx;
    TriSample samples[9];
    TriSolution sol;
    int k, n = 0;
    double tx = 3.0, ty = 4.0;

    memset(&ctx, 0, sizeof(ctx));
    ctx.has_venue_north = 1;
    ctx.venue_north_deg = 0.0;
    ctx.venue_north_sigma_deg = 1.0;
    ctx.has_declination = 1;

    /* 3 well-conditioned anchors with exact ranges, but deliberately wrong azimuth (45 deg off!). */
    {
        const double q_up = sqrt(0.5);
        for (k = 0; k < 3; k++) {
            samples[n++] = make_uwb_phone("u1", k * 0.1, 0.0, 0.0, hypot(tx, ty), 1, 50.0, 0, 0.0, q_up, 0, 0, q_up, 45.0);
            samples[n++] = make_uwb_phone("u2", k * 0.1, 10.0, 0.0, hypot(tx - 10.0, ty), 1, -50.0, 0, 0.0, q_up, 0, 0, q_up, 45.0);
            samples[n++] = make_uwb_phone("u3", k * 0.1, 0.0, 10.0, hypot(tx, ty - 10.0), 1, 55.0, 0, 0.0, q_up, 0, 0, q_up, 45.0);
        }
        expect(walk_tri_solve(samples, n, &s, &ctx, &sol) == 1, "3 well-conditioned ranges solve");
        expect(sol.used_direction == 0, "well-conditioned 3+ ranges solve from distances alone");
        expect(fabs(sol.x - tx) < 0.02 && fabs(sol.y - ty) < 0.02, "bad UWB angle cannot pull well-conditioned 3-range fix");

        /* Degenerate collinear 3 anchors along y=0: (0,0), (5,0), (10,0), true walker at (5, -4) -> bearing to (5,0) is 0 deg (North). */
        n = 0;
        for (k = 0; k < 3; k++) {
            samples[n++] = make_uwb_phone("c1", k * 0.1, 0.0, 0.0, hypot(5.0, 4.0), 0, 0.0, 0, 0.0, q_up, 0, 0, q_up, 45.0);
            samples[n++] = make_uwb_phone("c2", k * 0.1, 5.0, 0.0, 4.0, 1, 0.0, 0, 0.0, q_up, 0, 0, q_up, 45.0);
            samples[n++] = make_uwb_phone("c3", k * 0.1, 10.0, 0.0, hypot(5.0, 4.0), 0, 0.0, 0, 0.0, q_up, 0, 0, q_up, 45.0);
        }
    }
    s.tri_degen_err_m = 0.5; /* force collinear distance-only error to exceed degeneracy threshold or be singular */
    expect(walk_tri_solve(samples, n, &s, &ctx, &sol) == 1, "degenerate 3 collinear ranges rescued by UWB bearing");
    expect(sol.used_direction == 1, "degenerate 3+ ranges incorporate UWB direction");
    expect(fabs(sol.x - 5.0) < 0.1 && fabs(sol.y + 4.0) < 0.1, "collinear 3 ranges + bearing picks correct side (5,-4)");
}

/* 5. Offset sign direction: corrected = measured + offset. */
static void test_offset_sign_direction(void) {
    TriSettings s = explicit_settings();
    TriContext ctx;
    TriSample samples[3];
    TriSolution sol;
    double tx = 4.0, ty = 3.0;
    double r1 = hypot(tx, ty);
    double r2 = hypot(tx - 10.0, ty);
    double r3 = hypot(tx, ty - 10.0);
    memset(&ctx, 0, sizeof(ctx));

    /* Positive offset: measured = true - 1.5, offset = +1.5 -> corrected = true. */
    s.rtt_offset_m = 1.5;
    samples[0] = make_rtt("o1", 0.0, 0.0, r1 - 1.5, 0.2);
    samples[1] = make_rtt("o2", 10.0, 0.0, r2 - 1.5, 0.2);
    samples[2] = make_rtt("o3", 0.0, 10.0, r3 - 1.5, 0.2);
    expect(walk_tri_solve(samples, 3, &s, &ctx, &sol) == 1, "positive offset solve succeeds");
    expect(fabs(sol.x - tx) < 0.02 && fabs(sol.y - ty) < 0.02, "positive offset: corrected = measured + offset");

    /* Negative offset: measured = true + 1.5, offset = -1.5 -> corrected = true. */
    s.rtt_offset_m = -1.5;
    samples[0] = make_rtt("o1", 0.0, 0.0, r1 + 1.5, 0.2);
    samples[1] = make_rtt("o2", 10.0, 0.0, r2 + 1.5, 0.2);
    samples[2] = make_rtt("o3", 0.0, 10.0, r3 + 1.5, 0.2);
    expect(walk_tri_solve(samples, 3, &s, &ctx, &sol) == 1, "negative offset solve succeeds");
    expect(fabs(sol.x - tx) < 0.02 && fabs(sol.y - ty) < 0.02, "negative offset: corrected = measured + offset");

    /* Wrong sign must NOT recover (4,3). */
    s.rtt_offset_m = 1.5;
    expect(walk_tri_solve(samples, 3, &s, &ctx, &sol) == 1, "mismatched offset still solves elsewhere");
    expect(hypot(sol.x - tx, sol.y - ty) > 1.0, "opposite offset sign shifts solution away from true position");
}

/* 6. err_horizontal == sqrt(lambda_max(Cov_xy)) and >= max(err_east, err_north). */
static void test_covariance_eigenvalue_metrics(void) {
    TriSettings s = explicit_settings();
    TriContext ctx;
    TriSample samples[3];
    TriSolution sol;
    double tx = 5.0, ty = 5.0;
    double lmax, poly;
    memset(&ctx, 0, sizeof(ctx));

    /* Anisotropic oblique triangle producing non-zero Cov_xy. */
    samples[0] = make_rtt("e1", 0.0, 0.0, hypot(tx - 0.0, ty - 0.0), 0.2);
    samples[1] = make_rtt("e2", 8.0, 6.0, hypot(tx - 8.0, ty - 6.0), 0.2);
    samples[2] = make_rtt("e3", 2.0, 7.0, hypot(tx - 2.0, ty - 7.0), 0.6);

    expect(walk_tri_solve(samples, 3, &s, &ctx, &sol) == 1, "anisotropic solve succeeds");
    expect(fabs(sol.cov[1]) > 1e-4, "anisotropic geometry has non-zero off-diagonal Cov_xy");
    expect(fabs(sol.err_east - sqrt(sol.cov[0])) < 1e-9, "err_east == sqrt(Cov_xx)");
    expect(fabs(sol.err_north - sqrt(sol.cov[3])) < 1e-9, "err_north == sqrt(Cov_yy)");
    lmax = sol.err_horizontal * sol.err_horizontal;
    poly = lmax * lmax - (sol.cov[0] + sol.cov[3]) * lmax + (sol.cov[0] * sol.cov[3] - sol.cov[1] * sol.cov[1]);
    expect(fabs(poly) < 1e-9 * (sol.cov[0] + sol.cov[3]) * (sol.cov[0] + sol.cov[3]), "err_horizontal^2 is eigenvalue of Cov_xy");
    expect(sol.err_horizontal + 1e-12 >= fmax(sol.err_east, sol.err_north), "err_horizontal >= max(err_east, err_north)");
    expect(sol.err_horizontal > fmax(sol.err_east, sol.err_north), "strictly larger than marginals when Cov_xy != 0");
}

/* 7. Slant range vs phone height (2D) and 3D height solving. */
static void test_slant_height_and_3d(void) {
    TriSettings s = explicit_settings();
    TriContext ctx;
    TriSample samples[4];
    TriSolution sol;
    double tx = 4.0, ty = 3.0, tz = 1.2;
    double ceiling_z = 4.2; /* dz = 3.0 m above phone_height_m = 1.2 m */
    memset(&ctx, 0, sizeof(ctx));

    /* 3 ceiling APs with z = 4.2 m (all same height -> 2D slant model). */
    samples[0] = make_rtt("z1", 0.0, 0.0, sqrt((tx - 0.0) * (tx - 0.0) + (ty - 0.0) * (ty - 0.0) + (tz - ceiling_z) * (tz - ceiling_z)), 0.2);
    samples[0].has_az = 1;
    samples[0].az = ceiling_z;
    samples[0].has_sigma_v = 1;
    samples[0].sigma_v = 0.1;
    samples[1] = make_rtt("z2", 10.0, 0.0, sqrt((tx - 10.0) * (tx - 10.0) + (ty - 0.0) * (ty - 0.0) + (tz - ceiling_z) * (tz - ceiling_z)), 0.2);
    samples[1].has_az = 1;
    samples[1].az = ceiling_z;
    samples[2] = make_rtt("z3", 0.0, 10.0, sqrt((tx - 0.0) * (tx - 0.0) + (ty - 10.0) * (ty - 10.0) + (tz - ceiling_z) * (tz - ceiling_z)), 0.2);
    samples[2].has_az = 1;
    samples[2].az = ceiling_z;

    expect(walk_tri_solve(samples, 3, &s, &ctx, &sol) == 1, "2D slant solve succeeds");
    expect(sol.dim == 2 && !sol.has_err_up, "3 anchors solve in 2D with err_up unknown");
    expect(fabs(sol.x - tx) < 0.05 && fabs(sol.y - ty) < 0.05, "2D slant model recovers true horizontal (x,y)");

    /* 4 anchors with z spread >= 1.0 m -> 3D solve recovers (x, y, z) and sets err_up! */
    tz = 2.5;
    samples[0] = make_rtt("d1", 0.0, 0.0, sqrt(tx * tx + ty * ty + (tz - 0.0) * (tz - 0.0)), 0.2);
    samples[0].has_az = 1; samples[0].az = 0.0;
    samples[1] = make_rtt("d2", 10.0, 0.0, sqrt((tx - 10.0) * (tx - 10.0) + ty * ty + (tz - 0.5) * (tz - 0.5)), 0.2);
    samples[1].has_az = 1; samples[1].az = 0.5;
    samples[2] = make_rtt("d3", 0.0, 10.0, sqrt(tx * tx + (ty - 10.0) * (ty - 10.0) + (tz - 4.0) * (tz - 4.0)), 0.2);
    samples[2].has_az = 1; samples[2].az = 4.0;
    samples[3] = make_rtt("d4", 10.0, 10.0, sqrt((tx - 10.0) * (tx - 10.0) + (ty - 10.0) * (ty - 10.0) + (tz - 5.0) * (tz - 5.0)), 0.2);
    samples[3].has_az = 1; samples[3].az = 5.0;

    expect(walk_tri_solve(samples, 4, &s, &ctx, &sol) == 1, "3D solve succeeds");
    expect(sol.dim == 3 && sol.has_z && sol.has_err_up, "4 anchors with z spread solve in 3D");
    expect(fabs(sol.x - tx) < 0.05 && fabs(sol.y - ty) < 0.05 && fabs(sol.z - tz) < 0.05, "3D recovers (x,y,z)");
    expect(sol.err_up > 0.0 && isfinite(sol.err_up), "3D err_up is finite positive");
}

/* 8. Inverse-variance angle covariance check. */
static void test_inverse_variance_angle_covariance(void) {
    TriSettings s = explicit_settings();
    TriContext ctx;
    TriSample samples[3];
    TriSolution sol1, sol2;
    int k;
    double r = 10.0;
    double sig_theta1, expected_var_x1, expected_var_y1;

    memset(&ctx, 0, sizeof(ctx));
    ctx.has_venue_north = 1;
    ctx.venue_north_deg = 0.0;
    ctx.venue_north_sigma_deg = 0.0;
    ctx.has_declination = 1;

    /* Anchor due North at (0, 10), walker at (0, 0). Range is along Y, bearing cross-track is along X. */
    s.uwb_angle_sigma_deg = 5.0;
    s.uwb_angle_weight = 1.0;
    {
        const double q_up = sqrt(0.5);
        for (k = 0; k < 3; k++) {
            samples[k] = make_uwb_phone("ang1", k * 0.1, 0.0, 10.0, r, 1, 0.0, 0, 0.0, q_up, 0, 0, q_up, 45.0);
            samples[k].sigma_h = 0.2;
        }
    }
    expect(walk_tri_solve(samples, 3, &s, &ctx, &sol1) == 1, "angle covariance solve 1 succeeds");
    sig_theta1 = 5.0 * M_PI / 180.0;
    expected_var_x1 = (r * sig_theta1) * (r * sig_theta1) + 0.2 * 0.2;
    expected_var_y1 = 0.1 * 0.1 + 0.2 * 0.2; /* noise_floor^2 + sigma_h^2 along LOS */
    expect(fabs(sol1.cov[0] - expected_var_x1) < 0.02 * expected_var_x1, "cross-track Cov_xx matches inverse-variance angle formula");
    expect(fabs(sol1.cov[3] - expected_var_y1) < 0.02 * expected_var_y1, "radial Cov_yy matches range + anchor sigma_h along LOS");

    /* Double uwb_angle_sigma_deg -> cross-track variance scales up while radial variance stays unchanged. */
    s.uwb_angle_sigma_deg = 10.0;
    expect(walk_tri_solve(samples, 3, &s, &ctx, &sol2) == 1, "angle covariance solve 2 succeeds");
    expect(sol2.cov[0] > 3.5 * sol1.cov[0], "doubling angle sigma scales cross-track variance ~4x");
    expect(fabs(sol2.cov[3] - sol1.cov[3]) < 1e-6, "changing angle sigma leaves radial variance unchanged");
}

/* 9. Per-device combining: stillness, drift trim, outlier rejection, Ebyte rules. */
static void test_per_device_combining(void) {
    TriSettings s = explicit_settings();
    TriContext ctx;
    TriSample samples[20];
    TriSolution sol;
    int n = 0;
    memset(&ctx, 0, sizeof(ctx));

    /* Anchor 1 (RTT): 1 moving sample (dropped) + 1 clean sample at true range 5.0 */
    samples[n] = make_rtt("ap1", 0.0, 0.0, 9.0, 0.2);
    samples[n].moving = 1;
    n++;
    samples[n++] = make_rtt("ap1", 0.0, 0.0, 5.0, 0.2);

    /* Anchor 2 (Phone UWB): early drifting samples (8.0, 7.0) followed by clean tail (6.0, 6.0, 6.0) + 1 wild outlier (18.0) */
    samples[n++] = make_uwb_phone("u2", 0.0, 10.0, 0.0, 8.0, 0, 0, 0, 0, 0, 0, 0, 1, 45.0);
    samples[n++] = make_uwb_phone("u2", 0.5, 10.0, 0.0, 7.0, 0, 0, 0, 0, 0, 0, 0, 1, 45.0);
    samples[n++] = make_uwb_phone("u2", 1.0, 10.0, 0.0, hypot(3.0 - 10.0, 4.0), 0, 0, 0, 0, 0, 0, 0, 1, 45.0);
    samples[n++] = make_uwb_phone("u2", 1.5, 10.0, 0.0, hypot(3.0 - 10.0, 4.0), 0, 0, 0, 0, 0, 0, 0, 1, 45.0);
    samples[n++] = make_uwb_phone("u2", 2.0, 10.0, 0.0, hypot(3.0 - 10.0, 4.0), 0, 0, 0, 0, 0, 0, 0, 1, 45.0);
    samples[n++] = make_uwb_phone("u2", 2.5, 10.0, 0.0, 18.0, 0, 0, 0, 0, 0, 0, 0, 1, 45.0);

    /* Anchor 3 (Ebyte): drop zero, rejected, unparsed, stale; keep non-stale buffered! */
    samples[n++] = make_ebyte("m3", 0.0, 0.0, 10.0, 0.0, TRI_EBYTE_ZERO, 0, 0);
    samples[n++] = make_ebyte("m3", 0.1, 0.0, 10.0, 20.0, TRI_EBYTE_REJECTED, 0, 0);
    samples[n++] = make_ebyte("m3", 0.2, 0.0, 10.0, 20.0, TRI_EBYTE_UNPARSED, 0, 0);
    samples[n++] = make_ebyte("m3", 0.3, 0.0, 10.0, 20.0, TRI_EBYTE_OK, 1, 1); /* stale -> dropped */
    samples[n++] = make_ebyte("m3", 0.4, 0.0, 10.0, hypot(3.0, 4.0 - 10.0), TRI_EBYTE_OK, 0, 1); /* buffered non-stale -> kept */
    samples[n++] = make_ebyte("m3", 0.5, 0.0, 10.0, hypot(3.0, 4.0 - 10.0), TRI_EBYTE_OK, 0, 0);
    samples[n++] = make_ebyte("m3", 0.6, 0.0, 10.0, hypot(3.0, 4.0 - 10.0), TRI_EBYTE_OK, 0, 0);

    expect(walk_tri_solve(samples, n, &s, &ctx, &sol) == 1, "per-device combining recovers clean fix");
    expect(fabs(sol.x - 3.0) < 0.05 && fabs(sol.y - 4.0) < 0.05, "combining recovers (3,4) after drops/drift/outlier");
    expect(sol.n_moving_samples == 1, "counted moving sample drop");
    expect(sol.n_drops >= 4, "recorded structured drop reasons");
}

static const char *MIN_SCAN_HEADER =
    "WALK 2\n"
    "endian little\n"
    "record scan 5 fixed v u8 count seq i32 count t dt ms segment_id i32 count "
    "calculated object (x cm m y cm m z cm m err_east cmu m err_north cmu m err_up cmu m err_horizontal cmu m)\n"
    "END-HEADER\n";

static int append_empty_scan(Walk *w, int32_t seq, int32_t seg_id) {
    Val *m = val_new(BAG_MAP);
    Buf b;
    int rc;
    Val *v;
    v = val_new(BAG_I32); v->i = 1; val_put(m, "v", v);
    v = val_new(BAG_I32); v->i = seq; val_put(m, "seq", v);
    v = val_new(BAG_I32); v->i = seq * 1000; val_put(m, "t", v);
    v = val_new(BAG_I32); v->i = seg_id; val_put(m, "segment_id", v);
    buf_init(&b);
    val_to_bag(m, &b);
    rc = walk_append_bag(w, "scan", b.p, b.n);
    buf_free(&b);
    val_free(m);
    return rc;
}

/* 10. 1000 m fill losing to smaller real total + CRC-free in-place mirror backfill + invalid RTT keeping running solution. */
static void test_fill_and_in_place_mirror_backfill(const char *dir) {
    char path[512];
    Walk *w = NULL;
    WalkRead *r = NULL;
    uint8_t *bags = NULL;
    int bags_n = 0;
    TriSettings s = explicit_settings();
    TriContext ctx;
    TriSegCalcState seg_state;
    TriSolution sol;
    TriMotionSnap m1, m2;
    TriSegProjection proj_fill, proj_real1, proj_real2;
    TriMirrorResolution res[4];
    int bf[4];
    int n_res = 0, seg_upd = 0;
    uint64_t off1 = 0;
    uint8_t *ptr1;

    snprintf(path, sizeof(path), "%s/tri_test.wm", dir);
    remove(path);
    expect(walk_open(&w, path, MIN_SCAN_HEADER, 256 * 1024) == WALK_OK && w != NULL, "open test wm");
    expect(walk_reserve_segment(w, 1) == WALK_OK, "reserve segment 1");

    /* Test 1000 m fill vs real estimate on segment_start.calculated. */
    memset(&seg_state, 0, sizeof(seg_state));
    memset(&ctx, 0, sizeof(ctx)); /* venue north UNKNOWN */
    memset(&sol, 0, sizeof(sol));
    sol.solved = 1;
    sol.x = 5.0; sol.y = 4.0;
    sol.err_east = 0.3; sol.err_north = 0.3; sol.err_horizontal = 0.4;
    memset(&m1, 0, sizeof(m1));
    m1.has_ar = 1; m1.ar_tx = 3.0; m1.ar_tz = -2.0; m1.ar_cum_err = 0.2;

    walk_tri_project_segment_start(&sol, &m1, &ctx, 1000.0, &proj_fill);
    expect(proj_fill.valid && proj_fill.is_fill && fabs(proj_fill.err_horizontal - 1000.0) < 1e-6, "unknown north + displaced produces 1000 m fill");
    expect(walk_tri_update_segment_calculated(w, 1, &seg_state, &proj_fill) == 1, "initial 1000 m fill stored");

    /* Real estimate with known venue north replaces the 1000 m fill! */
    ctx.has_venue_north = 1;
    ctx.venue_north_deg = 0.0;
    ctx.venue_north_sigma_deg = 1.0;
    ctx.has_declination = 1;
    m1.has_seg_dir = 1; m1.seg_dir_rad = 0.0; m1.seg_dir_err_rad = 0.02; m1.seg_dir_is_true = 1;
    walk_tri_project_segment_start(&sol, &m1, &ctx, 1000.0, &proj_real1);
    expect(proj_real1.valid && !proj_real1.is_fill, "real estimate projected");
    expect(fabs(proj_real1.x - 2.0) < 0.02 && fabs(proj_real1.y - 2.0) < 0.02, "ARCore (tx=3, -tz=2) subtracted from (5,4) -> (2,2)");
    expect(walk_tri_update_segment_calculated(w, 1, &seg_state, &proj_real1) == 1, "real estimate replaces 1000 m fill");

    /* A later 1000 m fill must NEVER replace a stored real estimate. */
    expect(walk_tri_update_segment_calculated(w, 1, &seg_state, &proj_fill) == 0, "1000 m fill never replaces stored real estimate");

    /* A smaller real total replaces the stored real estimate. */
    sol.err_horizontal = 0.15;
    m1.ar_tx = 0.0; m1.ar_tz = 0.0; m1.ar_cum_err = 0.0;
    walk_tri_project_segment_start(&sol, &m1, &ctx, 1000.0, &proj_real2);
    expect(walk_tri_update_segment_calculated(w, 1, &seg_state, &proj_real2) == 1, "smaller real total replaces stored real estimate");

    /* Test worker commit: scan 1 is a 2-range mirror -> written unknown; scan 2 adds a 3rd range + invalid RTT -> resolves scan 1 and backfills in place! */
    walk_tri_worker_reset_segment();
    walk_tri_worker_begin_window(&s, &ctx);
    {
        TriSample u1 = make_uwb_phone("u1", 0.0, 0.0, 0.0, sqrt(41.0), 0, 0, 0, 0, 0, 0, 0, 1, 45.0);
        TriSample u2 = make_uwb_phone("u2", 0.0, 10.0, 0.0, sqrt(41.0), 0, 0, 0, 0, 0, 0, 0, 1, 45.0);
        int k;
        for (k = 0; k < 3; k++) {
            u1.t_s = k * 0.1; u2.t_s = k * 0.1;
            walk_tri_worker_add_sample(&u1);
            walk_tri_worker_add_sample(&u2);
        }
    }
    memset(&m1, 0, sizeof(m1));
    m1.has_ar = 1; m1.ar_tx = 0.0; m1.ar_tz = 0.0; m1.ar_cum_err = 0.0;
    m1.has_seg_dir = 1; m1.seg_dir_rad = 0.0; m1.seg_dir_err_rad = 0.01; m1.seg_dir_is_true = 1;

    expect(append_empty_scan(w, 1, 1) == WALK_OK, "append scan 1 with unknown calculated");
    ptr1 = walk_scan_fixed_ptr(w, 1, &off1);
    expect(ptr1 != NULL && off1 > 0, "saved fixed pointer exists for scan 1");

    walk_tri_worker_commit_walk(w, NULL, 0, 0, 1, 1, 1.0, &m1, NULL, 1000.0, &sol, res, bf, 4, &n_res, &seg_upd);
    expect(sol.solved == 0 && sol.mirror_present == 1, "scan 1 stays pending 2-range mirror");

    /* Scan 2: walker moved +2m North (ar_tz = -2 -> -tz = +2 -> (5, 6)), 3 UWB anchors + 1 INVALID reserved RTT (status 2, distance -1). */
    walk_tri_worker_begin_window(&s, &ctx);
    {
        double x2 = 5.0, y2 = 6.0;
        int k;
        for (k = 0; k < 3; k++) {
            TriSample a = make_uwb_phone("u1", k * 0.1, 0.0, 0.0, hypot(x2, y2), 0, 0, 0, 0, 0, 0, 0, 1, 45.0);
            TriSample b = make_uwb_phone("u2", k * 0.1, 10.0, 0.0, hypot(x2 - 10.0, y2), 0, 0, 0, 0, 0, 0, 0, 1, 45.0);
            TriSample c = make_uwb_phone("u3", k * 0.1, 5.0, 12.0, hypot(x2 - 5.0, y2 - 12.0), 0, 0, 0, 0, 0, 0, 0, 1, 45.0);
            walk_tri_worker_add_sample(&a);
            walk_tri_worker_add_sample(&b);
            walk_tri_worker_add_sample(&c);
        }
    }
    memset(&m2, 0, sizeof(m2));
    m2.has_ar = 1; m2.ar_tx = 0.0; m2.ar_tz = -2.0; m2.ar_cum_err = 0.05;
    m2.has_seg_dir = 1; m2.seg_dir_rad = 0.0; m2.seg_dir_err_rad = 0.01; m2.seg_dir_is_true = 1;
    {
        TriSample bad_rtt = make_rtt("badap", 0.0, 0.0, -1.0, 0.0);
        bad_rtt.rtt_status = 2;
        bad_rtt.rtt_successes = 0;
        walk_tri_worker_commit_walk(w, &bad_rtt, 1, 1, 2, 1, 2.0, &m2, NULL, 1000.0, &sol, res, bf, 4, &n_res, &seg_upd);
    }
    expect(sol.solved == 1 && fabs(sol.x - 5.0) < 0.05 && fabs(sol.y - 6.0) < 0.05,
           "invalid reserved RTT (-1, status 2) keeps running UWB solution at (5,6)");
    expect(n_res == 1 && res[0].scan_seq == 1 && bf[0] == 1, "scan 1 mirror resolved and backfilled in place");
    expect(fabs(res[0].x - 5.0) < 0.05 && fabs(res[0].y - 4.0) < 0.05, "winning mirror branch for scan 1 is (5,+4)");

    /* Post-commit buffer must be cleared: a follow-up commit with no new samples must NOT reuse scan 2's fix,
     * and adding only a moving=1 sample after commit must report moving/unsolved rather than stale OK. */
    walk_tri_worker_commit_walk(w, NULL, 0, 0, 3, 1, 3.0, &m2, NULL, 1000.0, &sol, res, bf, 4, &n_res, &seg_upd);
    expect(sol.solved == 0 && sol.status_code == TRI_STATUS_INSUFFICIENT,
           "post-commit empty window does not reuse prior scan samples");
    {
        TriSample mv = make_uwb_phone("u1", 3.1, 0.0, 0.0, 5.0, 0, 0, 0, 0, 0, 0, 0, 1, 45.0);
        mv.moving = 1;
        walk_tri_worker_add_sample(&mv);
        walk_tri_worker_commit_walk(w, NULL, 0, 0, 4, 1, 3.2, &m2, NULL, 1000.0, &sol, res, bf, 4, &n_res, &seg_upd);
        expect(sol.solved == 0 && sol.status_code == TRI_STATUS_MOVING,
               "moving sample after stationary commit is not mixed with old scan samples");
    }

    expect(walk_sync(w, 0) == WALK_OK, "sync test wm");
    walk_close(w);
    walk_tri_worker_stop();

    /* Reopen file cold from disk and verify scan 1's backfilled calculated slot and segment 1's calculated entry! */
    expect(walk_read_open(&r, path) == WALK_OK && r != NULL, "reopen test wm cold");
    expect(walk_read_bags(r, &bags, &bags_n) == WALK_OK && bags != NULL && bags_n > 4, "decode test wm records");
    {
        int found_scan1 = 0;
        int found_seg1 = 0;
        uint32_t count = (uint32_t)bags[0] | ((uint32_t)bags[1] << 8) | ((uint32_t)bags[2] << 16) | ((uint32_t)bags[3] << 24);
        int pos = 4;
        uint32_t idx;
        for (idx = 0; idx < count && pos + 6 <= bags_n; idx++) {
            uint16_t nlen = (uint16_t)(bags[pos] | (bags[pos + 1] << 8));
            char name[32];
            uint32_t blen;
            Val *v = NULL;
            int used = 0;
            pos += 2;
            if (nlen >= sizeof(name) || pos + nlen + 4 > bags_n) break;
            memcpy(name, bags + pos, nlen);
            name[nlen] = 0;
            pos += nlen;
            blen = (uint32_t)bags[pos] | ((uint32_t)bags[pos + 1] << 8) | ((uint32_t)bags[pos + 2] << 16) | ((uint32_t)bags[pos + 3] << 24);
            pos += 4;
            if (pos + (int)blen > bags_n) break;
            if (bag_parse(bags + pos, (int)blen, &v, &used) == 0 && v != NULL) {
                if (strcmp(name, "scan") == 0) {
                    Val *sq = val_map_get(v, "seq");
                    Val *calc = val_map_get(v, "calculated");
                    if (sq != NULL && sq->i == 1 && calc != NULL) {
                        Val *vx = val_map_get(calc, "x");
                        Val *vy = val_map_get(calc, "y");
                        Val *veh = val_map_get(calc, "err_horizontal");
                        if (vx != NULL && vy != NULL && veh != NULL &&
                            fabs(vx->d - 5.0) < 0.05 && fabs(vy->d - 4.0) < 0.05 && veh->d > 0.0) {
                            found_scan1 = 1;
                        }
                    }
                } else if (strcmp(name, "segment") == 0) {
                    Val *entries = val_map_get(v, "entries");
                    if (entries != NULL && entries->tag == BAG_LIST && entries->nkids == 6) {
                        Val *ce = entries->kids[5];
                        Val *vx = val_map_get(ce, "x");
                        Val *vy = val_map_get(ce, "y");
                        Val *veh = val_map_get(ce, "err_horizontal");
                        if (vx != NULL && vy != NULL && veh != NULL && veh->d < 10.0) {
                            found_seg1 = 1;
                        }
                    }
                }
                val_free(v);
            }
            pos += (int)blen;
        }
        expect(found_scan1 == 1, "cold reread confirms CRC-free in-place backfilled scan 1 calculated slot");
        expect(found_seg1 == 1, "cold reread confirms segment_start.calculated has real estimate (< 10 m, not 1000 m fill)");
    }
    free(bags);
    walk_read_close(r);
    remove(path);
}

static void test_gps_tie_fusion(void) {
    TriSettings s = explicit_settings();
    TriContext ctx;
    TriGpsTie gps;
    double cov0[3], cov20[3], cov50[3];
    double sn_rad = 5.0 * (3.14159265358979323846 / 180.0);
    double var_iso = 2.0 * 2.0 + 1.0 * 1.0 + 0.5 * 0.5; /* 5.25 */

    /* 1. Verify r_tie * sigma_north tangential covariance growth with distance from tie center. */
    memset(&gps, 0, sizeof(gps));
    gps.valid = 1;
    gps.fix_sigma_m = 2.0;
    gps.tie_center_x = 0.0;
    gps.tie_center_y = 0.0;
    gps.tie_row_sigma_m = 1.0;
    gps.tie_residual_m = 0.5;
    gps.north_sigma_deg = 5.0;

    gps.x = 0.0; gps.y = 0.0;
    expect(walk_tri_gps_tie_cov(&gps, cov0) == 1, "gps tie cov at r_tie=0 succeeds");
    expect(fabs(cov0[0] - var_iso) < 1e-9 && fabs(cov0[1]) < 1e-9 && fabs(cov0[2] - var_iso) < 1e-9,
           "at tie center cov_gps is purely isotropic var_iso");

    gps.x = 20.0; gps.y = 0.0;
    expect(walk_tri_gps_tie_cov(&gps, cov20) == 1, "gps tie cov at r_tie=20 succeeds");
    expect(fabs(cov20[0] - var_iso) < 1e-9, "radial cov_xx stays var_iso along +x");
    expect(fabs(cov20[2] - (var_iso + (20.0 * sn_rad) * (20.0 * sn_rad))) < 1e-6,
           "tangential cov_yy at r_tie=20 includes (r_tie * sigma_north)^2");

    gps.x = 50.0; gps.y = 0.0;
    expect(walk_tri_gps_tie_cov(&gps, cov50) == 1, "gps tie cov at r_tie=50 succeeds");
    expect(cov50[2] > cov20[2] && cov20[2] > cov0[2],
           "tangential covariance grows strictly with r_tie from tie center");
    expect(fabs(cov50[2] - (var_iso + (50.0 * sn_rad) * (50.0 * sn_rad))) < 1e-6,
           "tangential cov_yy at r_tie=50 matches exact formula");

    /* 2. Verify consistent inverse-variance fusion shrinks covariance and updates position/errors. */
    memset(&ctx, 0, sizeof(ctx));
    ctx.has_venue_north = 1;
    ctx.venue_north_deg = 0.0;
    ctx.venue_north_sigma_deg = 5.0;
    ctx.has_declination = 1;
    {
        TriSample samples[3];
        TriSolution sol;
        double rf_x, rf_y, rf_cxx, rf_cyy, rf_ee, rf_en, rf_eh;
        int fused;

        samples[0] = make_rtt("a1", 0.0, 0.0, hypot(5.0, 4.0), 1.5);
        samples[1] = make_rtt("a2", 10.0, 0.0, hypot(5.0, 4.0), 1.5);
        samples[2] = make_rtt("a3", 0.0, 8.0, hypot(5.0, 4.0), 1.5);
        expect(walk_tri_solve(samples, 3, &s, &ctx, &sol) == 1 && sol.solved == 1, "3-anchor RF solve for GPS fusion");
        rf_x = sol.x;
        rf_y = sol.y;
        rf_cxx = sol.cov[0];
        rf_cyy = sol.cov[3];
        rf_ee = sol.err_east;
        rf_en = sol.err_north;
        rf_eh = sol.err_horizontal;

        memset(&gps, 0, sizeof(gps));
        gps.valid = 1;
        gps.x = 5.6;
        gps.y = 4.3;
        gps.fix_sigma_m = 1.5;
        gps.tie_center_x = 0.0;
        gps.tie_center_y = 0.0;
        gps.tie_row_sigma_m = 0.5;
        gps.tie_residual_m = 0.2;
        gps.north_sigma_deg = 2.0;

        fused = walk_tri_fuse_gps(&sol, &gps, s.outlier_sigma);
        expect(fused == 1 && sol.gps_outcome == TRI_GPS_FUSED && sol.gps_fused == 1,
               "consistent GPS fix fuses into RF solution");
        expect(isfinite(sol.gps_mahalanobis) && sol.gps_mahalanobis < s.outlier_sigma,
               "consistent GPS Mahalanobis distance is below outlier_sigma");
        expect(fabs(sol.gps_outlier_sigma - s.outlier_sigma) < 1e-9, "gps_outlier_sigma recorded");
        expect(sol.x > rf_x && sol.x < gps.x && sol.y > rf_y && sol.y < gps.y,
               "fused position moves strictly between RF and GPS fixes");
        expect(sol.cov[0] < rf_cxx && sol.cov[3] < rf_cyy, "inverse-variance fusion shrinks covariance");
        expect(sol.err_east < rf_ee && sol.err_north < rf_en && sol.err_horizontal < rf_eh,
               "inverse-variance fusion shrinks err_east, err_north, and err_horizontal");
        expect(fabs(sol.err_east - sqrt(sol.cov[0])) < 1e-9 && fabs(sol.err_north - sqrt(sol.cov[3])) < 1e-9,
               "fused err_east and err_north match venue-axis marginal sigmas");
    }

    /* 3. Verify Mahalanobis distance (NOT squared) vs outlier_sigma: d ~ 2.2 (< 3.0, while d^2 ~ 4.84 > 3.0) MUST fuse,
     *    and an outlier GPS fix (d > 3.0) MUST be rejected leaving RF fix & covariance unchanged. */
    {
        TriSample samples[3];
        TriSolution sol_mid, sol_out;
        double rf_x, rf_y, rf_cxx, rf_cxy, rf_cyy, rf_eh;
        double s_tot_x, offset_x;

        samples[0] = make_rtt("a1", 0.0, 0.0, hypot(5.0, 4.0), 1.0);
        samples[1] = make_rtt("a2", 10.0, 0.0, hypot(5.0, 4.0), 1.0);
        samples[2] = make_rtt("a3", 0.0, 8.0, hypot(5.0, 4.0), 1.0);
        expect(walk_tri_solve(samples, 3, &s, &ctx, &sol_mid) == 1, "RF solve for Mahalanobis boundary");
        sol_out = sol_mid;
        rf_x = sol_out.x;
        rf_y = sol_out.y;
        rf_cxx = sol_out.cov[0];
        rf_cxy = sol_out.cov[1];
        rf_cyy = sol_out.cov[3];
        rf_eh = sol_out.err_horizontal;

        /* Place GPS tie center at RF fix so Cov_gps = 1.0^2 * I; pick offset so Mahalanobis distance ~ 2.2 (d^2 ~ 4.84 > 3.0). */
        s_tot_x = sqrt(sol_mid.cov[0] + 1.0);
        offset_x = 2.2 * s_tot_x;
        memset(&gps, 0, sizeof(gps));
        gps.valid = 1;
        gps.x = rf_x + offset_x;
        gps.y = rf_y;
        gps.fix_sigma_m = 1.0;
        gps.tie_center_x = gps.x;
        gps.tie_center_y = gps.y;
        gps.tie_row_sigma_m = 0.0;
        gps.tie_residual_m = 0.0;
        gps.north_sigma_deg = 0.0;
        expect(walk_tri_fuse_gps(&sol_mid, &gps, 3.0) == 1 && sol_mid.gps_fused == 1,
               "Mahalanobis distance 2.2 (< 3.0, d^2=4.84 > 3.0) is accepted, proving non-squared check");
        expect(sol_mid.gps_mahalanobis > 2.0 && sol_mid.gps_mahalanobis < 2.5,
               "Mahalanobis distance recorded as sqrt(d^2)");

        /* Outlier GPS fix far away (d > 3.0): rejected, RF solution & covariance untouched. */
        gps.x = rf_x + 25.0;
        gps.y = rf_y + 15.0;
        gps.tie_center_x = 0.0;
        gps.tie_center_y = 0.0;
        gps.north_sigma_deg = 2.0;
        expect(walk_tri_fuse_gps(&sol_out, &gps, 3.0) == 0, "outlier GPS fix is rejected");
        expect(sol_out.gps_outcome == TRI_GPS_REJECTED && sol_out.gps_fused == 0,
               "rejected GPS sets TRI_GPS_REJECTED and gps_fused=0");
        expect(sol_out.gps_mahalanobis > 3.0 && fabs(sol_out.gps_outlier_sigma - 3.0) < 1e-9,
               "rejected GPS logs Mahalanobis distance > outlier_sigma");
        expect(sol_out.x == rf_x && sol_out.y == rf_y &&
               sol_out.cov[0] == rf_cxx && sol_out.cov[1] == rf_cxy && sol_out.cov[3] == rf_cyy &&
               sol_out.err_horizontal == rf_eh,
               "rejected GPS leaves RF position and covariance completely unchanged");
    }

    /* 4. Verify r_tie * sigma_north is still included even when an absolute UWB bearing was used. */
    {
        TriSample uwb[3];
        TriSolution sol;
        int k;
        double cov_expected[3];
        double s00, s01, s11, det, si00, si01, si11, rx, ry, expected_maha;

        for (k = 0; k < 3; k++) {
            uwb[k] = make_uwb_phone("u1", k * 0.1, 0.0, 0.0, 5.0,
                                    1, 0.0, 0, 0.0, 1, 0.0, 0.01, 1, 45.0);
        }
        expect(walk_tri_solve(uwb, 3, &s, &ctx, &sol) == 1 && sol.solved == 1 && sol.used_direction == 1,
               "1-range + absolute UWB bearing solves with used_direction=1");

        memset(&gps, 0, sizeof(gps));
        gps.valid = 1;
        gps.x = sol.x;
        gps.y = sol.y + 3.0;
        gps.fix_sigma_m = 1.0;
        gps.tie_center_x = sol.x - 40.0; /* r_tie ~ 40 m along x -> large tangential sigma along y */
        gps.tie_center_y = sol.y + 3.0;
        gps.tie_row_sigma_m = 0.0;
        gps.tie_residual_m = 0.0;
        gps.north_sigma_deg = 5.0;

        walk_tri_gps_tie_cov(&gps, cov_expected);
        s00 = sol.cov[0] + cov_expected[0];
        s01 = sol.cov[1] + cov_expected[1];
        s11 = sol.cov[3] + cov_expected[2];
        det = s00 * s11 - s01 * s01;
        si00 = s11 / det;
        si01 = -s01 / det;
        si11 = s00 / det;
        rx = gps.x - sol.x;
        ry = gps.y - sol.y;
        expected_maha = sqrt(rx * (si00 * rx + si01 * ry) + ry * (si01 * rx + si11 * ry));

        expect(walk_tri_fuse_gps(&sol, &gps, 3.0) == 1 && sol.gps_fused == 1,
               "absolute UWB bearing solve still includes r_tie * sigma_north in Cov_gps");
        expect(fabs(sol.gps_mahalanobis - expected_maha) < 1e-6,
               "Mahalanobis distance with used_direction=1 matches full Cov_gps including r_tie * sigma_north");
    }

    /* 5. Verify GPS-only scan (no RF range solution) leaves scan.calculated unknown. */
    {
        TriSolution sol;
        int n_res = 0;
        walk_tri_worker_reset_segment();
        walk_tri_worker_begin_window(&s, &ctx);
        memset(&gps, 0, sizeof(gps));
        gps.valid = 1;
        gps.x = 5.0;
        gps.y = 4.0;
        gps.fix_sigma_m = 2.0;
        gps.tie_center_x = 0.0;
        gps.tie_center_y = 0.0;
        gps.north_sigma_deg = 5.0;
        walk_tri_worker_commit(NULL, 0, 0, 1, 1, 1.0, NULL, &gps, &sol, NULL, 0, &n_res);
        expect(sol.solved == 0 && sol.gps_outcome == TRI_GPS_NONE && sol.gps_fused == 0,
               "GPS-only scan with no RF range solution leaves scan.calculated unknown");
        walk_tri_worker_stop();
    }
}

int main(int argc, char **argv) {
    const char *dir = (argc > 1 && argv[1] != NULL && argv[1][0] != 0) ? argv[1] : ".";
    test_3_anchor_recovery();
    test_2_anchor_mirrors_and_collapse();
    test_1_range_plus_bearing();
    test_distance_priority_over_angle();
    test_offset_sign_direction();
    test_covariance_eigenvalue_metrics();
    test_slant_height_and_3d();
    test_inverse_variance_angle_covariance();
    test_per_device_combining();
    test_fill_and_in_place_mirror_backfill(dir);
    test_gps_tie_fusion();

    if (failures != 0) {
        fprintf(stderr, "walk_tri_test: %d failures\n", failures);
        return 1;
    }
    printf("walk_tri_test ok\n");
    return 0;
}
