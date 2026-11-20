#ifndef WALK_CODEC_H
#define WALK_CODEC_H

#include "walk_bag.h"
#include "walk_schema.h"

#include <stddef.h>

int walk_encode_record(const Rec *rec, const Val *map, Buf *payload);
int walk_decode_record(const Rec *rec, const uint8_t *payload, int len, Val **out);
int walk_frame(int type_code, const uint8_t *payload, int payload_len, Buf *out);
int walk_check_frame(const uint8_t *frame, size_t len, int *type, const uint8_t **payload, int *payload_len);
int walk_jni_len(size_t n);

#endif
