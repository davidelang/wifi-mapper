#include "walk_engine.h"

#include <math.h>
#include <stdlib.h>
#include <string.h>

static int cmp_fix(const void *a, const void *b) {
    const StopFix *fa = (const StopFix *)a;
    const StopFix *fb = (const StopFix *)b;
    if (fa->time_ms < fb->time_ms) return -1;
    if (fa->time_ms > fb->time_ms) return 1;
    return fa->differential - fb->differential;
}

static double clamp_rho(double rho) {
    if (rho < 0) return 0;
    if (rho > 0.99) return 0.99;
    return rho;
}

/* n_w is W^2/Σw^2. Unweighted weights are 1, so n_w is the count. */
static double n_weight(const double *w, int n, int weighted) {
    double sw = 0;
    double sw2 = 0;
    int i;
    if (!weighted) return (double)n;
    for (i = 0; i < n; i++) {
        sw += w[i];
        sw2 += w[i] * w[i];
    }
    if (sw2 <= 0) return 0;
    return (sw * sw) / sw2;
}

/*
 * σ_ind is 1/√W for weights 1/σ². n_eff clamps n_w(1−ρ)/(1+ρ) to [1, n_w].
 * σ_c is σ_ind · √(n_w/n_eff). σ_stop is max(σ_c, the weighted RMS).
 * One weighted fix has n_eff 1, so σ_c is exactly σ.
 */
static void mean_axis(const double *x, const double *w, int n, int weighted, double *mean, double *sigma, double *rms, double rho) {
    double sw = 0;
    double sx = 0;
    double sr = 0;
    int i;
    if (n <= 0) {
        *mean = 0;
        *sigma = NAN;
        *rms = 0;
        return;
    }
    if (!weighted) {
        for (i = 0; i < n; i++) sx += x[i];
        *mean = sx / n;
        for (i = 0; i < n; i++) {
            double r = x[i] - *mean;
            sr += r * r;
        }
        *rms = sqrt(sr / n);
        *sigma = n < 2 ? NAN : *rms;
        return;
    }
    for (i = 0; i < n; i++) {
        sw += w[i];
        sx += w[i] * x[i];
    }
    *mean = sw == 0 ? 0 : sx / sw;
    for (i = 0; i < n; i++) {
        double r = x[i] - *mean;
        sr += w[i] * r * r;
    }
    *rms = sw == 0 ? 0 : sqrt(sr / sw);
    {
        double n_w = n_weight(w, n, 1);
        double n_eff;
        double indep;
        double sigma_c;
        if (n_w < 1) n_w = 1;
        n_eff = n_w * (1.0 - rho) / (1.0 + rho);
        if (n_eff < 1) n_eff = 1;
        if (n_eff > n_w) n_eff = n_w;
        indep = sw == 0 ? 0 : 1.0 / sqrt(sw);
        sigma_c = indep * sqrt(n_w / n_eff);
        *sigma = sigma_c > *rms ? sigma_c : *rms;
    }
}

/* Residual lag-1 when estimated and the count reaches min_fixes. Otherwise exp(−Δt/τ). Never below that floor. */
static double series_rho(const double *a, const double *b, int n, int has_b, double rho_floor, int estimated, int min_fixes) {
    double rho = rho_floor;
    double ma = 0;
    double mb = 0;
    double num = 0;
    double den = 0;
    int k;
    if (!(estimated && n >= min_fixes && n >= 2)) return clamp_rho(rho);
    for (k = 0; k < n; k++) {
        ma += a[k];
        if (has_b) mb += b[k];
    }
    ma /= n;
    if (has_b) mb /= n;
    for (k = 0; k < n; k++) {
        double ra = a[k] - ma;
        double rb = has_b ? b[k] - mb : 0;
        den += ra * ra + rb * rb;
        if (k + 1 < n) {
            double ra2 = a[k + 1] - ma;
            double rb2 = has_b ? b[k + 1] - mb : 0;
            num += ra * ra2 + rb * rb2;
        }
    }
    if (den > 0) rho = num / den;
    if (rho < rho_floor) rho = rho_floor;
    return clamp_rho(rho);
}

int walk_stop_mean(const StopFix *fixes, int n, int estimated, double tau_s, int min_fixes, StopMean *out) {
    StopFix *rows;
    int i, m;
    double *east, *north, *alt, *w, *vw;
    double dt_sum = 0;
    int dt_n = 0;
    double rho;
    double rho_floor;
    double mean_dt;
    double n_eff;
    double n_w;
    double e_mean, n_mean, a_mean;
    double e_sigma, n_sigma, a_sigma;
    double e_rms, n_rms, a_rms;
    int weighted;
    if (out == NULL) return WALK_ENCODE;
    memset(out, 0, sizeof(*out));
    out->accuracy = NAN;
    out->vertical_accuracy = NAN;
    if (n <= 0 || fixes == NULL) return WALK_OK;
    rows = (StopFix *)malloc((size_t)n * sizeof(StopFix));
    if (rows == NULL) return WALK_IO;
    memcpy(rows, fixes, (size_t)n * sizeof(StopFix));
    qsort(rows, (size_t)n, sizeof(StopFix), cmp_fix);
    m = 0;
    for (i = 0; i < n; i++) {
        if (m > 0 && rows[m - 1].time_ms == rows[i].time_ms) {
            if (rows[i].differential) rows[m - 1] = rows[i];
            continue;
        }
        rows[m++] = rows[i];
    }
    east = (double *)calloc((size_t)m * 5, sizeof(double));
    if (east == NULL) {
        free(rows);
        return WALK_IO;
    }
    north = east + m;
    alt = north + m;
    w = alt + m;
    vw = w + m;
    {
        int use = 0;
        int any_sigma = 0;
        for (i = 0; i < m; i++) {
            if (rows[i].has_sigma && rows[i].sigma > 0) any_sigma = 1;
        }
        weighted = any_sigma;
        {
            int prev = -1;
            int saw_diff = 0;
            for (i = 0; i < m; i++) {
                if (weighted && !(rows[i].has_sigma && rows[i].sigma > 0)) continue;
                east[use] = rows[i].east;
                north[use] = rows[i].north;
                if (rows[i].has_sigma && rows[i].sigma > 0) w[use] = 1.0 / (rows[i].sigma * rows[i].sigma);
                else w[use] = 1;
                if (rows[i].differential) saw_diff = 1;
                if (prev >= 0 && rows[i].time_ms > rows[prev].time_ms) {
                    dt_sum += (double)(rows[i].time_ms - rows[prev].time_ms) / 1000.0;
                    dt_n++;
                }
                prev = i;
                use++;
            }
            out->differential = saw_diff;
        }
        if (use == 0) {
            free(east);
            free(rows);
            return WALK_OK;
        }
        /* One fix with no σ is not an anchor. Accuracy stays absent, never 0. Altitude still folds. */
        if (tau_s <= 0) tau_s = 30;
        if (!weighted && use < 2) {
            out->east = east[0];
            out->north = north[0];
            out->n = use;
            out->ok = 0;
        } else {
            mean_dt = dt_n > 0 ? dt_sum / dt_n : tau_s;
            rho_floor = exp(-mean_dt / tau_s);
            rho = series_rho(east, north, use, 1, rho_floor, estimated, min_fixes);
            mean_axis(east, w, use, weighted, &e_mean, &e_sigma, &e_rms, rho);
            mean_axis(north, w, use, weighted, &n_mean, &n_sigma, &n_rms, rho);
            out->east = e_mean;
            out->north = n_mean;
            out->accuracy = e_sigma > n_sigma ? e_sigma : n_sigma;
            out->n = use;
            n_w = n_weight(w, use, weighted);
            if (n_w < 1) n_w = 1;
            n_eff = n_w * (1.0 - rho) / (1.0 + rho);
            if (n_eff < 1) n_eff = 1;
            if (n_eff > n_w) n_eff = n_w;
            out->n_eff = n_eff;
            out->rho = rho;
            out->span_s = m >= 2 ? (double)(rows[m - 1].time_ms - rows[0].time_ms) / 1000.0 : 0;
            out->unweighted = weighted ? 0 : 1;
            out->ok = 1;
        }
        {
            int au = 0;
            int alt_weighted = 0;
            double alt_dt = 0;
            int alt_dt_n = 0;
            int alt_prev = -1;
            double alt_rho;
            double alt_floor;
            for (i = 0; i < m; i++) {
                if (!rows[i].has_alt) continue;
                if (rows[i].has_v_sigma && rows[i].v_sigma > 0) alt_weighted = 1;
            }
            for (i = 0; i < m; i++) {
                if (!rows[i].has_alt) continue;
                if (alt_weighted && !(rows[i].has_v_sigma && rows[i].v_sigma > 0)) continue;
                if (alt_prev >= 0 && rows[i].time_ms > rows[alt_prev].time_ms) {
                    alt_dt += (double)(rows[i].time_ms - rows[alt_prev].time_ms) / 1000.0;
                    alt_dt_n++;
                }
                alt_prev = i;
                alt[au] = rows[i].alt;
                if (rows[i].has_v_sigma && rows[i].v_sigma > 0) vw[au] = 1.0 / (rows[i].v_sigma * rows[i].v_sigma);
                else vw[au] = 1;
                au++;
            }
            if (alt_weighted || au >= 2) {
                double alt_mean_dt = alt_dt_n > 0 ? alt_dt / alt_dt_n : (tau_s > 0 ? tau_s : 30);
                alt_floor = exp(-alt_mean_dt / tau_s);
                alt_rho = series_rho(alt, NULL, au, 0, alt_floor, estimated, min_fixes);
                mean_axis(alt, vw, au, alt_weighted, &a_mean, &a_sigma, &a_rms, alt_rho);
                if (alt_weighted || au >= 2) {
                    out->alt = a_mean;
                    out->has_alt = isfinite(a_sigma) ? 1 : 0;
                    out->vertical_accuracy = a_sigma;
                }
            }
        }
        free(east);
        free(rows);
        return WALK_OK;
    }
}

/* The segment stays unless the mapped position moves by at least merge_m. A better rank or a tighter accuracy at the same point does not move it. A worse rank stays. A same-rank grade drop stays. */
int walk_anchor_move(
    int old_rank, int new_rank, double old_accuracy, double new_accuracy, int venue_tie, int new_grade, int old_grade,
    double moved_m, double merge_m) {
    (void)old_accuracy;
    (void)new_accuracy;
    (void)venue_tie;
    if (!(moved_m >= merge_m)) return 0;
    if (new_rank < old_rank) return 0;
    if (new_rank == old_rank && new_grade < old_grade) return 0;
    return 1;
}
