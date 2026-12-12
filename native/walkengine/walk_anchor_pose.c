#include "walk_engine.h"

#include <math.h>
#include <pthread.h>
#include <string.h>

/* Phone pose from known anchors. This thread does not place the path and does not read the walk. */

enum { ANCHOR_CAP = 64 };

typedef struct AnchorRange {
    double x, y, range, sigma;
} AnchorRange;

static pthread_mutex_t pose_mu = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t pose_cv = PTHREAD_COND_INITIALIZER;
static pthread_t pose_thread;
static int pose_started;
static int pose_stop;
static int pose_dirty;
static AnchorRange pose_ranges[ANCHOR_CAP];
static int pose_n;

int walk_anchor_pose_solve(const double *packed, int n, double *x_out, double *y_out) {
    double x = 0;
    double y = 0;
    int i;
    int iter;
    int usable = 0;
    int stepped = 0;
    if (packed == NULL || x_out == NULL || y_out == NULL || n <= 0) return 0;
    for (i = 0; i < n; i++) {
        double range = packed[i * 4 + 2];
        double sigma = packed[i * 4 + 3];
        if (!(sigma > 0) || !isfinite(range)) continue;
        usable += 1;
        x += packed[i * 4];
        y += packed[i * 4 + 1];
    }
    if (usable < 2) return 0;
    x /= usable;
    y /= usable;
    for (iter = 0; iter < 8; iter++) {
        double a00 = 0, a01 = 0, a11 = 0, bx = 0, by = 0;
        double det, sx, sy;
        for (i = 0; i < n; i++) {
            double ax = packed[i * 4];
            double ay = packed[i * 4 + 1];
            double range = packed[i * 4 + 2];
            double sigma = packed[i * 4 + 3];
            double dx, dy, r, jx, jy, resid;
            if (!(sigma > 0) || !isfinite(range)) continue;
            dx = x - ax;
            dy = y - ay;
            r = hypot(dx, dy);
            if (r < 1e-6) {
                dx = 1e-3;
                dy = 0;
                r = 1e-3;
            }
            resid = (r - range) / sigma;
            jx = (dx / r) / sigma;
            jy = (dy / r) / sigma;
            a00 += jx * jx;
            a01 += jx * jy;
            a11 += jy * jy;
            bx += jx * resid;
            by += jy * resid;
        }
        det = a00 * a11 - a01 * a01;
        if (fabs(det) < 1e-18) break;
        stepped = 1;
        sx = (a11 * bx - a01 * by) / det;
        sy = (a00 * by - a01 * bx) / det;
        x -= sx;
        y -= sy;
        if (hypot(sx, sy) < 1e-4) break;
    }
    if (!isfinite(x) || !isfinite(y)) return 0;
    if (!stepped) {
        int apart = 0;
        int j;
        for (i = 0; i < n; i++) {
            double ax = packed[i * 4];
            double ay = packed[i * 4 + 1];
            double range = packed[i * 4 + 2];
            double sigma = packed[i * 4 + 3];
            double err;
            if (!(sigma > 0) || !isfinite(range)) continue;
            err = fabs(hypot(x - ax, y - ay) - range);
            if (err > fmax(0.05, 0.25 * fabs(range))) return 0;
            for (j = 0; j < i; j++) {
                if (hypot(ax - packed[j * 4], ay - packed[j * 4 + 1]) > 1e-3) apart = 1;
            }
        }
        if (!apart) return 0;
    }
    *x_out = x;
    *y_out = y;
    return 1;
}

static void publish_pose(const AnchorRange *rows, int n) {
    double packed[ANCHOR_CAP * 4];
    double fields[16];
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
    if (!ok) return;
    memset(fields, 0, sizeof(fields));
    fields[0] = 1;
    fields[1] = x;
    fields[2] = y;
    fields[4] = 3;
    {
        double prev[16];
        if (walk_pos_read(prev, 16)) {
            fields[6] = prev[6];
            fields[7] = prev[7];
            fields[8] = prev[8];
            fields[9] = prev[9];
            fields[10] = prev[10];
            fields[11] = prev[11];
            fields[12] = prev[12];
            fields[13] = prev[13];
        } else {
            fields[6] = NAN;
            fields[7] = NAN;
            fields[8] = NAN;
            fields[9] = NAN;
            fields[10] = NAN;
            fields[11] = NAN;
            fields[12] = NAN;
            fields[13] = NAN;
        }
    }
    walk_pos_publish(fields, 16);
}

static void *pose_loop(void *arg) {
    AnchorRange local[ANCHOR_CAP];
    int n;
    (void)arg;
    for (;;) {
        pthread_mutex_lock(&pose_mu);
        while (!pose_stop && !pose_dirty) pthread_cond_wait(&pose_cv, &pose_mu);
        if (pose_stop && !pose_dirty) {
            pthread_mutex_unlock(&pose_mu);
            break;
        }
        n = pose_n;
        if (n > ANCHOR_CAP) n = ANCHOR_CAP;
        memcpy(local, pose_ranges, (size_t)n * sizeof(AnchorRange));
        pose_dirty = 0;
        pthread_mutex_unlock(&pose_mu);
        if (n > 0) publish_pose(local, n);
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
