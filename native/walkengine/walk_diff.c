#include "walk_engine.h"

#include <math.h>
#ifndef M_PI
#define M_PI 3.14159265358979323846
#endif
#include <stdlib.h>
#include <string.h>

static const double WGS_A = 6378137.0;
static const double WGS_E2 = 6.69437999014e-3;
static const double AGE_M_PER_S = 0.01;

static void geodetic_to_ecef(double lat_deg, double lon_deg, double h, double out[3]) {
    double lat = lat_deg * M_PI / 180.0;
    double lon = lon_deg * M_PI / 180.0;
    double s = sin(lat);
    double n = WGS_A / sqrt(1.0 - WGS_E2 * s * s);
    double c = cos(lat);
    out[0] = (n + h) * c * cos(lon);
    out[1] = (n + h) * c * sin(lon);
    out[2] = (n * (1.0 - WGS_E2) + h) * s;
}

static void ecef_to_geodetic(double x, double y, double z, double out[3]) {
    double lon = atan2(y, x);
    double p = hypot(x, y);
    double lat = atan2(z, p * (1.0 - WGS_E2));
    double h = 0;
    int i;
    for (i = 0; i < 8; i++) {
        double s = sin(lat);
        double n = WGS_A / sqrt(1.0 - WGS_E2 * s * s);
        h = p / cos(lat) - n;
        lat = atan2(z, p * (1.0 - WGS_E2 * n / (n + h)));
    }
    out[0] = lat * 180.0 / M_PI;
    out[1] = lon * 180.0 / M_PI;
    out[2] = h;
}

static void enu_to_ecef(double lat_deg, double lon_deg, double east, double north, double up, double out[3]) {
    double lat = lat_deg * M_PI / 180.0;
    double lon = lon_deg * M_PI / 180.0;
    double sl = sin(lat);
    double cl = cos(lat);
    double so = sin(lon);
    double co = cos(lon);
    out[0] = -so * east - sl * co * north + cl * co * up;
    out[1] = co * east - sl * so * north + cl * so * up;
    out[2] = cl * north + sl * up;
}

static void enu_offset(double lat_deg, double lon_deg, double h, double de, double dn, double du, double out[3]) {
    double lat = lat_deg * M_PI / 180.0;
    double sin_l = sin(lat);
    double n = WGS_A / sqrt(1.0 - WGS_E2 * sin_l * sin_l);
    double m = WGS_A * (1.0 - WGS_E2) / pow(1.0 - WGS_E2 * sin_l * sin_l, 1.5);
    double d_lat = dn / (m + h);
    double d_lon = de / ((n + h) * cos(lat));
    out[0] = lat_deg + d_lat * 180.0 / M_PI;
    out[1] = lon_deg + d_lon * 180.0 / M_PI;
    out[2] = h + du;
}

static int solve_normal(const double *design, const double *y, int rows, double step[4]) {
    double a[4][5];
    int r, c, i, col;
    memset(a, 0, sizeof(a));
    for (r = 0; r < 4; r++) {
        for (c = 0; c < 4; c++) {
            double sum = 0;
            for (i = 0; i < rows; i++) sum += design[i * 4 + r] * design[i * 4 + c];
            a[r][c] = sum;
        }
        {
            double sum = 0;
            for (i = 0; i < rows; i++) sum += design[i * 4 + r] * y[i];
            a[r][4] = sum;
        }
    }
    for (col = 0; col < 4; col++) {
        int pivot = col;
        double best = fabs(a[col][col]);
        for (r = col + 1; r < 4; r++) {
            double v = fabs(a[r][col]);
            if (v > best) {
                best = v;
                pivot = r;
            }
        }
        if (best < 1e-12) return -1;
        if (pivot != col) {
            double tmp[5];
            memcpy(tmp, a[col], sizeof(tmp));
            memcpy(a[col], a[pivot], sizeof(tmp));
            memcpy(a[pivot], tmp, sizeof(tmp));
        }
        {
            double div = a[col][col];
            for (c = col; c <= 4; c++) a[col][c] /= div;
        }
        for (r = 0; r < 4; r++) {
            double factor;
            if (r == col) continue;
            factor = a[r][col];
            if (factor == 0) continue;
            for (c = col; c <= 4; c++) a[r][c] -= factor * a[col][c];
        }
    }
    for (r = 0; r < 4; r++) step[r] = a[r][4];
    return 0;
}

static int invert4(const double m[4][4], double inv[4][4]) {
    double a[4][8];
    int r, c, col;
    memset(a, 0, sizeof(a));
    for (r = 0; r < 4; r++) {
        for (c = 0; c < 4; c++) a[r][c] = m[r][c];
        a[r][r + 4] = 1;
    }
    for (col = 0; col < 4; col++) {
        int pivot = col;
        double best = fabs(a[col][col]);
        for (r = col + 1; r < 4; r++) {
            double v = fabs(a[r][col]);
            if (v > best) {
                best = v;
                pivot = r;
            }
        }
        if (best < 1e-14) return -1;
        if (pivot != col) {
            double tmp[8];
            memcpy(tmp, a[col], sizeof(tmp));
            memcpy(a[col], a[pivot], sizeof(tmp));
            memcpy(a[pivot], tmp, sizeof(tmp));
        }
        {
            double div = a[col][col];
            for (c = col; c < 8; c++) a[col][c] /= div;
        }
        for (r = 0; r < 4; r++) {
            double factor;
            if (r == col) continue;
            factor = a[r][col];
            if (factor == 0) continue;
            for (c = col; c < 8; c++) a[r][c] -= factor * a[col][c];
        }
    }
    for (r = 0; r < 4; r++) {
        for (c = 0; c < 4; c++) inv[r][c] = a[r][c + 4];
    }
    return 0;
}

int walk_solve_diff(
    double bx, double by, double bz,
    const double *rows, int n,
    int has_seed, double seed_lat, double seed_lon, int has_h, double seed_h,
    double age_ms,
    double out[5]) {
    double lat, lon, h;
    double *design;
    double *y;
    double *east;
    double *north;
    double *up;
    int i;
    int pass;
    double step[4];
    double user[3];
    double ss;
    int dof;
    double sigma0;
    double normal[4][4];
    double inv[4][4];
    double horiz;
    double sigma_h;
    double sigma_u;
    double age_term;
    double accuracy;
    if (n < 4 || rows == NULL || out == NULL) return -1;
    design = (double *)calloc((size_t)n * 7, sizeof(double));
    if (design == NULL) return -1;
    y = design + n * 4;
    east = (double *)calloc((size_t)n * 3, sizeof(double));
    if (east == NULL) {
        free(design);
        return -1;
    }
    north = east + n;
    up = north + n;
    for (i = 0; i < n; i++) {
        double delta = rows[i * 3];
        double az = rows[i * 3 + 1] * M_PI / 180.0;
        double el = rows[i * 3 + 2] * M_PI / 180.0;
        double c = cos(el);
        east[i] = c * sin(az);
        north[i] = c * cos(az);
        up[i] = sin(el);
        (void)delta;
    }
    if (has_seed) {
        lat = seed_lat;
        lon = seed_lon;
        h = has_h ? seed_h : 0;
    } else {
        double geo[3];
        ecef_to_geodetic(bx, by, bz, geo);
        lat = geo[0];
        lon = geo[1];
        h = has_h ? seed_h : geo[2];
    }
    for (pass = 0; pass < 5; pass++) {
        geodetic_to_ecef(lat, lon, h, user);
        for (i = 0; i < n; i++) {
            double e[3];
            enu_to_ecef(lat, lon, east[i], north[i], up[i], e);
            y[i] = rows[i * 3] - (e[0] * (bx - user[0]) + e[1] * (by - user[1]) + e[2] * (bz - user[2]));
            design[i * 4] = -east[i];
            design[i * 4 + 1] = -north[i];
            design[i * 4 + 2] = -up[i];
            design[i * 4 + 3] = 1;
        }
        if (solve_normal(design, y, n, step) != 0) {
            free(east);
            free(design);
            return -1;
        }
        {
            double moved[3];
            enu_offset(lat, lon, h, step[0], step[1], step[2], moved);
            lat = moved[0];
            lon = moved[1];
            h = moved[2];
        }
    }
    if (!isfinite(lat) || !isfinite(lon) || !isfinite(h)) {
        free(east);
        free(design);
        return -1;
    }
    geodetic_to_ecef(lat, lon, h, user);
    for (i = 0; i < n; i++) {
        double e[3];
        enu_to_ecef(lat, lon, east[i], north[i], up[i], e);
        y[i] = rows[i * 3] - (e[0] * (bx - user[0]) + e[1] * (by - user[1]) + e[2] * (bz - user[2]));
        design[i * 4] = -east[i];
        design[i * 4 + 1] = -north[i];
        design[i * 4 + 2] = -up[i];
        design[i * 4 + 3] = 1;
    }
    if (solve_normal(design, y, n, step) != 0) {
        free(east);
        free(design);
        return -1;
    }
    {
        double moved[3];
        enu_offset(lat, lon, h, step[0], step[1], step[2], moved);
        lat = moved[0];
        lon = moved[1];
        h = moved[2];
    }
    ss = 0;
    for (i = 0; i < n; i++) {
        double predicted = 0;
        int k;
        for (k = 0; k < 4; k++) predicted += design[i * 4 + k] * step[k];
        ss += (y[i] - predicted) * (y[i] - predicted);
    }
    dof = n - 4;
    if (dof < 1) dof = 1;
    sigma0 = sqrt(ss / dof);
    memset(normal, 0, sizeof(normal));
    for (i = 0; i < n; i++) {
        int r, c;
        for (r = 0; r < 4; r++) {
            for (c = 0; c < 4; c++) normal[r][c] += design[i * 4 + r] * design[i * 4 + c];
        }
    }
    if (invert4(normal, inv) != 0) {
        free(east);
        free(design);
        return -1;
    }
    horiz = inv[0][0] + inv[1][1];
    if (!isfinite(horiz) || horiz < 0 || !isfinite(inv[2][2]) || inv[2][2] < 0) {
        free(east);
        free(design);
        return -1;
    }
    sigma_h = sigma0 * sqrt(horiz);
    if (sigma_h < 0.05) sigma_h = 0.05;
    sigma_u = sigma0 * sqrt(inv[2][2]);
    if (sigma_u < 0.05) sigma_u = 0.05;
    age_term = age_ms / 1000.0 * AGE_M_PER_S;
    accuracy = sigma_h > age_term ? sigma_h : age_term;
    if (!isfinite(accuracy) || accuracy < 0 || !isfinite(sigma_u)) {
        free(east);
        free(design);
        return -1;
    }
    out[0] = lat;
    out[1] = lon;
    out[2] = h;
    out[3] = accuracy;
    out[4] = sigma_u;
    free(east);
    free(design);
    return 0;
}
