#ifndef WALK_BAG_H
#define WALK_BAG_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

enum {
    BAG_I32 = 1,
    BAG_F64 = 2,
    BAG_STR = 3,
    BAG_BOOL = 4,
    BAG_MAP = 5,
    BAG_LIST = 6,
    BAG_I64 = 7
};

typedef struct Val Val;

struct Val {
    int tag;
    int64_t i;
    double d;
    char *s;
    Val **kids;
    int nkids;
};

typedef struct Buf {
    uint8_t *p;
    int n;
    int cap;
} Buf;

void buf_init(Buf *b);
void buf_reset(Buf *b);
void buf_free(Buf *b);
int buf_reserve(Buf *b, int more);
int buf_u8(Buf *b, unsigned v);
int buf_u16(Buf *b, unsigned v);
int buf_u32(Buf *b, uint32_t v);
int buf_u64(Buf *b, uint64_t v);
int buf_i64(Buf *b, int64_t v);
int buf_f64(Buf *b, double v);
int buf_bytes(Buf *b, const void *p, int n);

Val *val_new(int tag);
void val_free(Val *v);
int val_put(Val *map, const char *key, Val *value);
Val *val_map_get(const Val *map, const char *key);
int val_truth(const Val *v);

int bag_parse(const uint8_t *p, int n, Val **out, int *used);
int val_to_bag(const Val *v, Buf *b);

int put_count_records(Buf *b, int count);
int put_named_bag(Buf *b, const char *name, const uint8_t *bag, int bag_len);

#ifdef __cplusplus
}
#endif

#endif
