#include "walk_engine.h"

#include <math.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>

#ifndef M_PI
#define M_PI 3.14159265358979323846
#endif

typedef struct FastPoint {
    double lx, ly, wx, wy, acc;
    int seq;
    int64_t time_ms;
} FastPoint;

typedef struct FastState {
    char *key;
    int n;
    int moving;
    int first_seq;
    int last_seq;
    double sum_u, sum_ulx, sum_uly, sum_uwx, sum_uwy;
    double sum_ulx2, sum_uly2, sum_ulxly;
    double sum_uwx2, sum_uwy2;
    double sum_ulxwx, sum_ulxwy, sum_ulywx, sum_ulywy;
    int64_t *times;
    int ntimes;
    int ctimes;
    FastPoint *local_hull;
    int nlocal;
    int clocal;
    FastPoint *world_hull;
    int nworld;
    int cworld;
    FastPoint last;
    int has_last;
    struct FastState *next;
} FastState;

static FastState *g_states;
static pthread_mutex_t g_mu = PTHREAD_MUTEX_INITIALIZER;

static double wrap_pi(double rad) {
    double value = fmod(rad, 2.0 * M_PI);
    if (value > M_PI) value -= 2.0 * M_PI;
    if (value <= -M_PI) value += 2.0 * M_PI;
    return value;
}

static double ang_diff(double a, double b) {
    double d = wrap_pi(a - b);
    return d < 0 ? -d : d;
}

static FastState *find_state(const char *key) {
    FastState *s;
    for (s = g_states; s != NULL; s = s->next) {
        if (strcmp(s->key, key) == 0) return s;
    }
    return NULL;
}

static void free_state(FastState *s) {
    if (s == NULL) return;
    free(s->key);
    free(s->times);
    free(s->local_hull);
    free(s->world_hull);
    free(s);
}

static void drop_key(const char *key) {
    FastState **link = &g_states;
    while (*link != NULL) {
        if (strcmp((*link)->key, key) == 0) {
            FastState *dead = *link;
            *link = dead->next;
            free_state(dead);
            return;
        }
        link = &(*link)->next;
    }
}

static int copy_points(FastPoint **dst, int *nd, int *cd, const FastPoint *src, int n) {
    FastPoint *p;
    if (n <= 0) {
        free(*dst);
        *dst = NULL;
        *nd = 0;
        *cd = 0;
        return 0;
    }
    p = (FastPoint *)malloc((size_t)n * sizeof(FastPoint));
    if (p == NULL) return -1;
    memcpy(p, src, (size_t)n * sizeof(FastPoint));
    free(*dst);
    *dst = p;
    *nd = n;
    *cd = n;
    return 0;
}

static FastState *clone_state(const FastState *src) {
    FastState *s = (FastState *)calloc(1, sizeof(FastState));
    size_t n;
    if (s == NULL) return NULL;
    n = strlen(src->key);
    s->key = (char *)malloc(n + 1);
    if (s->key == NULL) {
        free(s);
        return NULL;
    }
    memcpy(s->key, src->key, n + 1);
    s->n = src->n;
    s->moving = src->moving;
    s->first_seq = src->first_seq;
    s->last_seq = src->last_seq;
    s->sum_u = src->sum_u;
    s->sum_ulx = src->sum_ulx;
    s->sum_uly = src->sum_uly;
    s->sum_uwx = src->sum_uwx;
    s->sum_uwy = src->sum_uwy;
    s->sum_ulx2 = src->sum_ulx2;
    s->sum_uly2 = src->sum_uly2;
    s->sum_ulxly = src->sum_ulxly;
    s->sum_uwx2 = src->sum_uwx2;
    s->sum_uwy2 = src->sum_uwy2;
    s->sum_ulxwx = src->sum_ulxwx;
    s->sum_ulxwy = src->sum_ulxwy;
    s->sum_ulywx = src->sum_ulywx;
    s->sum_ulywy = src->sum_ulywy;
    s->last = src->last;
    s->has_last = src->has_last;
    if (src->ntimes > 0) {
        s->times = (int64_t *)malloc((size_t)src->ntimes * sizeof(int64_t));
        if (s->times == NULL) {
            free_state(s);
            return NULL;
        }
        memcpy(s->times, src->times, (size_t)src->ntimes * sizeof(int64_t));
        s->ntimes = src->ntimes;
        s->ctimes = src->ntimes;
    }
    if (copy_points(&s->local_hull, &s->nlocal, &s->clocal, src->local_hull, src->nlocal) != 0 ||
        copy_points(&s->world_hull, &s->nworld, &s->cworld, src->world_hull, src->nworld) != 0) {
        free_state(s);
        return NULL;
    }
    return s;
}

typedef struct Hv {
    double x, y;
    int index;
} Hv;

static int cmp_hv(const void *a, const void *b) {
    const Hv *pa = (const Hv *)a;
    const Hv *pb = (const Hv *)b;
    if (pa->x < pb->x) return -1;
    if (pa->x > pb->x) return 1;
    if (pa->y < pb->y) return -1;
    if (pa->y > pb->y) return 1;
    return pa->index - pb->index;
}

static double hv_cross(Hv o, Hv a, Hv b) {
    return (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x);
}

static int convex_of(const FastPoint *points, int n, int world, FastPoint **out, int *nout) {
    Hv *sorted;
    Hv *lower;
    Hv *upper;
    int i, ln, un, used_n;
    FastPoint *kept;
    if (n <= 0) {
        *out = NULL;
        *nout = 0;
        return 0;
    }
    if (n <= 2) {
        kept = (FastPoint *)malloc((size_t)n * sizeof(FastPoint));
        if (kept == NULL) return -1;
        memcpy(kept, points, (size_t)n * sizeof(FastPoint));
        *out = kept;
        *nout = n;
        return 0;
    }
    sorted = (Hv *)malloc((size_t)n * sizeof(Hv));
    lower = (Hv *)malloc((size_t)n * sizeof(Hv));
    upper = (Hv *)malloc((size_t)n * sizeof(Hv));
    if (sorted == NULL || lower == NULL || upper == NULL) {
        free(sorted);
        free(lower);
        free(upper);
        return -1;
    }
    for (i = 0; i < n; i++) {
        sorted[i].x = world ? points[i].wx : points[i].lx;
        sorted[i].y = world ? points[i].wy : points[i].ly;
        sorted[i].index = i;
    }
    qsort(sorted, (size_t)n, sizeof(Hv), cmp_hv);
    ln = 0;
    for (i = 0; i < n; i++) {
        while (ln >= 2 && hv_cross(lower[ln - 2], lower[ln - 1], sorted[i]) <= 0.0) ln--;
        lower[ln++] = sorted[i];
    }
    un = 0;
    for (i = n - 1; i >= 0; i--) {
        while (un >= 2 && hv_cross(upper[un - 2], upper[un - 1], sorted[i]) <= 0.0) un--;
        upper[un++] = sorted[i];
    }
    if (ln > 0) ln--;
    if (un > 0) un--;
    used_n = ln + un;
    if (used_n < 2) {
        kept = (FastPoint *)malloc((size_t)n * sizeof(FastPoint));
        if (kept == NULL) {
            free(sorted);
            free(lower);
            free(upper);
            return -1;
        }
        for (i = 0; i < n; i++) kept[i] = points[sorted[i].index];
        free(sorted);
        free(lower);
        free(upper);
        *out = kept;
        *nout = n;
        return 0;
    }
    kept = (FastPoint *)malloc((size_t)used_n * sizeof(FastPoint));
    if (kept == NULL) {
        free(sorted);
        free(lower);
        free(upper);
        return -1;
    }
    for (i = 0; i < ln; i++) kept[i] = points[lower[i].index];
    for (i = 0; i < un; i++) kept[ln + i] = points[upper[i].index];
    free(sorted);
    free(lower);
    free(upper);
    *out = kept;
    *nout = used_n;
    return 0;
}

static int grow_hull(FastPoint **hull, int *nh, int *ch, const FastPoint *point, int world) {
    FastPoint *joined;
    FastPoint *next;
    int nout;
    int i;
    joined = (FastPoint *)malloc((size_t)(*nh + 1) * sizeof(FastPoint));
    if (joined == NULL) return -1;
    for (i = 0; i < *nh; i++) joined[i] = (*hull)[i];
    joined[*nh] = *point;
    if (convex_of(joined, *nh + 1, world, &next, &nout) != 0) {
        free(joined);
        return -1;
    }
    free(joined);
    free(*hull);
    *hull = next;
    *nh = nout;
    *ch = nout;
    (void)ch;
    return 0;
}

static int remember_time(FastState *s, int64_t time) {
    if (s->ntimes == s->ctimes) {
        int cap = s->ctimes == 0 ? 8 : s->ctimes * 2;
        int64_t *next = (int64_t *)realloc(s->times, (size_t)cap * sizeof(int64_t));
        if (next == NULL) return -1;
        s->times = next;
        s->ctimes = cap;
    }
    s->times[s->ntimes++] = time;
    return 0;
}

static int state_add(FastState *s, const FastPoint *point) {
    double u = 1.0 / (point->acc * point->acc < 1e-6 ? 1e-6 : point->acc * point->acc);
    if (s->n == 0 || point->seq < s->first_seq) s->first_seq = point->seq;
    if (s->n == 0 || point->seq > s->last_seq) s->last_seq = point->seq;
    s->n += 1;
    s->moving += 1;
    s->sum_u += u;
    s->sum_ulx += u * point->lx;
    s->sum_uly += u * point->ly;
    s->sum_uwx += u * point->wx;
    s->sum_uwy += u * point->wy;
    s->sum_ulx2 += u * point->lx * point->lx;
    s->sum_uly2 += u * point->ly * point->ly;
    s->sum_ulxly += u * point->lx * point->ly;
    s->sum_uwx2 += u * point->wx * point->wx;
    s->sum_uwy2 += u * point->wy * point->wy;
    s->sum_ulxwx += u * point->lx * point->wx;
    s->sum_ulxwy += u * point->lx * point->wy;
    s->sum_ulywx += u * point->ly * point->wx;
    s->sum_ulywy += u * point->ly * point->wy;
    if (remember_time(s, point->time_ms) != 0) return -1;
    if (grow_hull(&s->local_hull, &s->nlocal, &s->clocal, point, 0) != 0) return -1;
    if (grow_hull(&s->world_hull, &s->nworld, &s->cworld, point, 1) != 0) return -1;
    s->last = *point;
    s->has_last = 1;
    return 0;
}

static int farthest(const FastPoint *points, int n, int world, FastPoint *a, FastPoint *b) {
    int i, j;
    double best = -1;
    if (n < 2) return 0;
    *a = points[0];
    *b = points[1];
    for (i = 0; i < n; i++) {
        double ax = world ? points[i].wx : points[i].lx;
        double ay = world ? points[i].wy : points[i].ly;
        for (j = i + 1; j < n; j++) {
            double bx = world ? points[j].wx : points[j].lx;
            double by = world ? points[j].wy : points[j].ly;
            double dx = ax - bx;
            double dy = ay - by;
            double d = hypot(dx, dy);
            if (d > best) {
                best = d;
                *a = points[i];
                *b = points[j];
            }
        }
    }
    return 1;
}

static double state_scale(const FastState *s, int gps_frame) {
    FastPoint a, b;
    double local, world;
    if (gps_frame) return 1.0;
    if (!farthest(s->local_hull, s->nlocal, 0, &a, &b)) return 1.0;
    local = hypot(b.lx - a.lx, b.ly - a.ly);
    if (local < 1e-9) return 1.0;
    world = hypot(b.wx - a.wx, b.wy - a.wy);
    return world / local;
}

static void state_translation(const FastState *s, double yaw, double scale, double *tx, double *ty) {
    double c, sn;
    if (s->sum_u <= 0.0) {
        *tx = 0;
        *ty = 0;
        return;
    }
    c = cos(yaw);
    sn = sin(yaw);
    *tx = (s->sum_uwx - (scale * c * s->sum_ulx - scale * sn * s->sum_uly)) / s->sum_u;
    *ty = (s->sum_uwy - (scale * sn * s->sum_ulx + scale * c * s->sum_uly)) / s->sum_u;
}

static double quad_term(double k, double p, double q, double sum_u, double sum_uw, double sum_uw2, double sum_ulx, double sum_uly, double sum_ulx2, double sum_uly2, double sum_ulxly, double sum_ulxw, double sum_ulyw) {
    return k * k * sum_u + p * p * sum_ulx2 + q * q * sum_uly2 + sum_uw2 + 2.0 * k * p * sum_ulx + 2.0 * k * q * sum_uly - 2.0 * k * sum_uw + 2.0 * p * q * sum_ulxly - 2.0 * p * sum_ulxw - 2.0 * q * sum_ulyw;
}

static double state_norm(const FastState *s, double tx, double ty, double yaw, double scale) {
    double c, sn, p, q, r, t, sum;
    if (s->n <= 0) return 0;
    c = cos(yaw);
    sn = sin(yaw);
    p = scale * c;
    q = -scale * sn;
    r = scale * sn;
    t = scale * c;
    sum = quad_term(tx, p, q, s->sum_u, s->sum_uwx, s->sum_uwx2, s->sum_ulx, s->sum_uly, s->sum_ulx2, s->sum_uly2, s->sum_ulxly, s->sum_ulxwx, s->sum_ulywx) +
        quad_term(ty, r, t, s->sum_u, s->sum_uwy, s->sum_uwy2, s->sum_ulx, s->sum_uly, s->sum_ulx2, s->sum_uly2, s->sum_ulxly, s->sum_ulxwy, s->sum_ulywy);
    if (sum < 0) sum = 0;
    return sqrt(sum / (double)s->n);
}

static int point_ok(const FastState *trial, const FastState *prev, const FastPoint *point, const double *settings, double yaw, int gps_frame, int ar_frame) {
    double scale, tx, ty, turned_x, turned_y, err, limit;
    scale = state_scale(trial, gps_frame);
    if (!isfinite(scale) || scale <= 0.05) return 0;
    if (!gps_frame && (scale < settings[3] || scale > settings[4])) return 0;
    (void)ar_frame;
    state_translation(trial, yaw, scale, &tx, &ty);
    turned_x = scale * (cos(yaw) * point->lx - sin(yaw) * point->ly);
    turned_y = scale * (sin(yaw) * point->lx + cos(yaw) * point->ly);
    err = hypot(tx + turned_x - point->wx, ty + turned_y - point->wy);
    limit = settings[1] * (point->acc > 1e-6 ? point->acc : 1e-6);
    if (err > limit) return 0;
    if (prev->has_last) {
        double lx = point->lx - prev->last.lx;
        double ly = point->ly - prev->last.ly;
        double wx = point->wx - prev->last.wx;
        double wy = point->wy - prev->last.wy;
        if (hypot(lx, ly) >= 0.5 && hypot(wx, wy) >= 0.5) {
            double chord = wrap_pi(atan2(wy, wx) - atan2(ly, lx));
            if (ang_diff(chord, yaw) > settings[5] * M_PI / 180.0) return 0;
        }
    }
    return 1;
}

static void fill_out(const FastState *s, const double *settings, double yaw, int gps_frame, double out[10]) {
    double raw, scale, tx, ty, norm, span_d, acc;
    FastPoint a, b;
    int span_ok, grade;
    raw = state_scale(s, gps_frame);
    if (gps_frame) scale = 1.0;
    else if (isfinite(raw) && raw > 0.05) scale = raw;
    else scale = 1.0;
    state_translation(s, yaw, scale, &tx, &ty);
    norm = state_norm(s, tx, ty, yaw, scale);
    span_ok = 0;
    if (farthest(s->world_hull, s->nworld, 1, &a, &b)) {
        span_d = hypot(b.wx - a.wx, b.wy - a.wy);
        acc = a.acc > b.acc ? a.acc : b.acc;
        span_ok = span_d > settings[0] * acc;
    }
    grade = (s->n >= 2 && span_ok && norm <= settings[2]) ? 3 : 2;
    if (s->n >= 2 && norm > settings[1]) grade = 1;
    out[0] = 1;
    out[1] = grade;
    out[2] = tx;
    out[3] = ty;
    out[4] = scale;
    out[5] = norm;
    out[6] = s->n;
    out[7] = s->first_seq;
    out[8] = s->last_seq;
    out[9] = s->moving;
}

static FastPoint point_from(const double *p) {
    FastPoint pt;
    pt.lx = p[0];
    pt.ly = p[1];
    pt.wx = p[2];
    pt.wy = p[3];
    pt.acc = p[4];
    pt.seq = (int)p[5];
    pt.time_ms = (int64_t)p[6];
    return pt;
}

void walk_fast_clear(void) {
    pthread_mutex_lock(&g_mu);
    while (g_states != NULL) {
        FastState *s = g_states;
        g_states = s->next;
        free_state(s);
    }
    pthread_mutex_unlock(&g_mu);
}

int walk_fast_has(const char *key) {
    int found;
    if (key == NULL) return 0;
    pthread_mutex_lock(&g_mu);
    found = find_state(key) != NULL;
    pthread_mutex_unlock(&g_mu);
    return found;
}

int walk_fast_time(const char *key, int64_t time) {
    FastState *s;
    int i, found = 0;
    if (key == NULL) return 0;
    pthread_mutex_lock(&g_mu);
    s = find_state(key);
    if (s != NULL) {
        for (i = 0; i < s->ntimes; i++) {
            if (s->times[i] == time) found = 1;
        }
    }
    pthread_mutex_unlock(&g_mu);
    return found;
}

int walk_fast_seed(const char *key, const double *points, int n, const double *settings, double yaw, int gps_frame) {
    FastState *s;
    int i;
    (void)settings;
    (void)yaw;
    (void)gps_frame;
    if (key == NULL || n < 0 || (n > 0 && points == NULL)) return 0;
    pthread_mutex_lock(&g_mu);
    drop_key(key);
    if (n < 2) {
        pthread_mutex_unlock(&g_mu);
        return 0;
    }
    s = (FastState *)calloc(1, sizeof(FastState));
    if (s == NULL) {
        pthread_mutex_unlock(&g_mu);
        return 0;
    }
    s->key = (char *)malloc(strlen(key) + 1);
    if (s->key == NULL) {
        free(s);
        pthread_mutex_unlock(&g_mu);
        return 0;
    }
    memcpy(s->key, key, strlen(key) + 1);
    for (i = 0; i < n; i++) {
        FastPoint pt = point_from(points + (size_t)i * 7);
        if (state_add(s, &pt) != 0) {
            free_state(s);
            pthread_mutex_unlock(&g_mu);
            return 0;
        }
    }
    if (s->n < 2) {
        free_state(s);
        pthread_mutex_unlock(&g_mu);
        return 0;
    }
    s->next = g_states;
    g_states = s;
    pthread_mutex_unlock(&g_mu);
    return 1;
}

int walk_fast_add(const char *key, const double *point, const double *settings, double yaw, int gps_frame, int ar_frame, double out[10]) {
    FastState *prev;
    FastState *trial;
    FastPoint pt;
    if (out != NULL) memset(out, 0, 10 * sizeof(double));
    if (key == NULL || point == NULL || settings == NULL || out == NULL) return WALK_ENCODE;
    pthread_mutex_lock(&g_mu);
    prev = find_state(key);
    if (prev == NULL) {
        pthread_mutex_unlock(&g_mu);
        return WALK_ENCODE;
    }
    pt = point_from(point);
    trial = clone_state(prev);
    if (trial == NULL) {
        pthread_mutex_unlock(&g_mu);
        return WALK_IO;
    }
    if (state_add(trial, &pt) != 0 || !point_ok(trial, prev, &pt, settings, yaw, gps_frame, ar_frame)) {
        free_state(trial);
        pthread_mutex_unlock(&g_mu);
        return WALK_OK;
    }
    fill_out(trial, settings, yaw, gps_frame, out);
    drop_key(key);
    trial->next = g_states;
    g_states = trial;
    pthread_mutex_unlock(&g_mu);
    return WALK_OK;
}
