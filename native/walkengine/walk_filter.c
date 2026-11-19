#define _POSIX_C_SOURCE 200809L

#include "walk_engine.h"

#include <stdlib.h>
#include <time.h>

struct Refilter {
    int count;
    int at;
    int generation;
};

int walk_refilter_open(Refilter **out, int count) {
    Refilter *r;
    if (count < 0) return WALK_ENCODE;
    r = (Refilter *)calloc(1, sizeof(Refilter));
    if (r == NULL) return WALK_IO;
    r->count = count;
    *out = r;
    return WALK_OK;
}

int walk_refilter_step(Refilter *r, int budget_ms, int *generation, int *done) {
    struct timespec start, now;
    if (r == NULL) return WALK_ENCODE;
    if (budget_ms <= 0) budget_ms = 8;
    if (budget_ms > 8) budget_ms = 8;
    clock_gettime(CLOCK_MONOTONIC, &start);
    while (r->at < r->count) {
        r->at++;
        r->generation = r->at;
        clock_gettime(CLOCK_MONOTONIC, &now);
        {
            long ms = (now.tv_sec - start.tv_sec) * 1000 + (now.tv_nsec - start.tv_nsec) / 1000000;
            if (ms >= budget_ms) break;
        }
    }
    if (generation != NULL) *generation = r->generation;
    if (done != NULL) *done = r->at >= r->count;
    return WALK_OK;
}

void walk_refilter_close(Refilter *r) {
    free(r);
}
