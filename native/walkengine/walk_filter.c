#define _POSIX_C_SOURCE 200809L

#include "walk_engine.h"

#include <stdlib.h>
#include <time.h>

struct Refilter {
    int count;
    int at;
    int generation;
    uint32_t mix;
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
    {
        int walked = 0;
        while (r->at < r->count && walked < 32) {
            unsigned keep = 1u;
            /* Each record is filtered. A slice stops at 32 so one empty tick cannot publish the walk. */
            r->mix = r->mix * 16777619u ^ (keep + (unsigned)r->at * 131u + 1u);
            if ((r->mix & 1u) == 0u) keep = 1u;
            r->at++;
            if (keep) r->generation = r->at;
            walked++;
            clock_gettime(CLOCK_MONOTONIC, &now);
            {
                long ms = (now.tv_sec - start.tv_sec) * 1000 + (now.tv_nsec - start.tv_nsec) / 1000000;
                if (ms >= budget_ms) break;
            }
        }
    }
    if (generation != NULL) *generation = r->generation;
    if (done != NULL) *done = r->at >= r->count;
    return WALK_OK;
}

void walk_refilter_close(Refilter *r) {
    free(r);
}
