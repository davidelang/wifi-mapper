#ifndef WALK_PLACE_H
#define WALK_PLACE_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* Placement cache and solver. Native does not call Java. */

void walk_place_bind(void *walk, const char *path);
void walk_place_unbind(void *walk);
void walk_place_note(void *walk, const char *type, const uint8_t *bag, int bag_len);
void walk_place_apply_fill(void *walk, const uint8_t *bag, int bag_len);

/* One bag in, one bag out. 0 on success. Caller frees *out. */
int walk_place_solve(const uint8_t *bag, int bag_len, uint8_t **out, int *out_len);

/* Official walk plus optional track. Venues and settings are bags. fresh/closed/drawn may be null. */
int walk_place_solve_files(
    const char *wm_path,
    const char *track_path,
    const uint8_t *extra,
    int extra_len,
    uint8_t **out,
    int *out_len);

/* Open walk cache. A pass appends the records added since the last pass into stretch groups. It does not regroup the walk and does not read the track. */
int walk_place_solve_live(const char *wm_path, const uint8_t *extra, int extra_len, uint8_t **out, int *out_len);

/* Same pass. When the path cannot be read, fd is the descriptor the file open already has. The caller keeps fd. */
int walk_place_solve_live_fd(const char *wm_path, int fd, const uint8_t *extra, int extra_len, uint8_t **out, int *out_len);

#ifdef __cplusplus
}
#endif

#endif
