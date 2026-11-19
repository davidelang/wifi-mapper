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

static void mean_axis(const double *x, const double *w, int n, int weighted, double *mean, double *sigma, double *rms, double rho) {
    double sw = 0;
    double sx = 0;
    double sr = 0;
    int i;
    if (n <= 0) {
        *mean = 0;
        *sigma = 0;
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
        *sigma = *rms;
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
        double indep = sw == 0 ? 0 : 1.0 / sqrt(sw);
        double factor = (1.0 - rho) <= 1e-12 ? 1e6 : sqrt((1.0 + rho) / (1.0 - rho));
        *sigma = indep * factor;
    }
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
    double e_mean, n_mean, a_mean;
    double e_sigma, n_sigma, a_sigma;
    double e_rms, n_rms, a_rms;
    int weighted;
    if (out == NULL) return WALK_ENCODE;
    memset(out, 0, sizeof(*out));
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
        mean_dt = dt_n > 0 ? dt_sum / dt_n : (tau_s > 0 ? tau_s : 30);
        if (tau_s <= 0) tau_s = 30;
        rho_floor = exp(-mean_dt / tau_s);
        rho = rho_floor;
        if (estimated && use >= min_fixes && use >= 3) {
            double me = 0, mn = 0, num = 0, den = 0;
            int k;
            for (k = 0; k < use; k++) {
                me += east[k];
                mn += north[k];
            }
            me /= use;
            mn /= use;
            for (k = 0; k < use; k++) {
                double re = east[k] - me;
                double rn = north[k] - mn;
                den += re * re + rn * rn;
                if (k + 1 < use) {
                    double re2 = east[k + 1] - me;
                    double rn2 = north[k + 1] - mn;
                    num += re * re2 + rn * rn2;
                }
            }
            if (den > 0) rho = num / den;
            if (rho < rho_floor) rho = rho_floor;
        }
        rho = clamp_rho(rho);
        mean_axis(east, w, use, weighted, &e_mean, &e_sigma, &e_rms, rho);
        mean_axis(north, w, use, weighted, &n_mean, &n_sigma, &n_rms, rho);
        out->east = e_mean;
        out->north = n_mean;
        out->accuracy = e_sigma > n_sigma ? e_sigma : n_sigma;
        if (!weighted) out->accuracy = e_rms > n_rms ? e_rms : n_rms;
        else {
            double rms = e_rms > n_rms ? e_rms : n_rms;
            if (rms > out->accuracy) out->accuracy = rms;
        }
        out->n = use;
        n_eff = use * (1.0 - rho) / (1.0 + rho);
        if (n_eff < 1) n_eff = 1;
        if (n_eff > use) n_eff = use;
        out->n_eff = n_eff;
        out->rho = rho;
        out->span_s = m >= 2 ? (double)(rows[m - 1].time_ms - rows[0].time_ms) / 1000.0 : 0;
        /* differential is set from the fixes that stayed in the mean */
        out->unweighted = weighted ? 0 : 1;
        out->ok = 1;
        {
            int au = 0;
            int alt_weighted = 0;
            for (i = 0; i < m; i++) {
                if (!rows[i].has_alt) continue;
                if (rows[i].has_v_sigma && rows[i].v_sigma > 0) alt_weighted = 1;
            }
            for (i = 0; i < m; i++) {
                if (!rows[i].has_alt) continue;
                if (alt_weighted && !(rows[i].has_v_sigma && rows[i].v_sigma > 0)) continue;
                alt[au] = rows[i].alt;
                if (rows[i].has_v_sigma && rows[i].v_sigma > 0) vw[au] = 1.0 / (rows[i].v_sigma * rows[i].v_sigma);
                else vw[au] = 1;
                au++;
            }
            if (au > 0) {
                mean_axis(alt, vw, au, alt_weighted, &a_mean, &a_sigma, &a_rms, rho);
                out->alt = a_mean;
                out->has_alt = 1;
                out->vertical_accuracy = alt_weighted ? (a_rms > a_sigma ? a_rms : a_sigma) : a_rms;
            }
        }
        free(east);
        free(rows);
        return WALK_OK;
    }
}

int walk_anchor_move(int old_rank, int new_rank, double old_accuracy, double new_accuracy, int venue_tie, int new_grade, int old_grade) {
    double margin;
    if (new_rank > old_rank) return 1;
    if (new_rank < old_rank) return 0;
    if (new_grade < old_grade) return 0;
    if (!venue_tie) return 0;
    margin = old_accuracy * 0.05;
    if (margin < 0.10) margin = 0.10;
    if (new_accuracy <= 0 || old_accuracy <= 0) return 0;
    return new_accuracy <= old_accuracy - margin;
}
