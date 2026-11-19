#ifndef WALK_CRC_H
#define WALK_CRC_H

#include <stdint.h>

uint32_t walk_crc32(const uint8_t *data, int len);
uint32_t walk_crc32_2(const uint8_t *a, int a_len, const uint8_t *b, int b_len);

#endif
