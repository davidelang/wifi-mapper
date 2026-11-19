#include "walk_crc.h"

uint32_t walk_crc32(const uint8_t *data, int len) {
    uint32_t crc = 0xffffffffu;
    int i;
    for (i = 0; i < len; i++) {
        int bit;
        crc ^= data[i];
        for (bit = 0; bit < 8; bit++) {
            uint32_t mask = -(crc & 1u);
            crc = (crc >> 1) ^ (0xedb88320u & mask);
        }
    }
    return ~crc;
}

uint32_t walk_crc32_2(const uint8_t *a, int a_len, const uint8_t *b, int b_len) {
    uint32_t crc = 0xffffffffu;
    int i;
    const uint8_t *parts[2];
    int lens[2];
    int p;
    parts[0] = a;
    lens[0] = a_len;
    parts[1] = b;
    lens[1] = b_len;
    for (p = 0; p < 2; p++) {
        for (i = 0; i < lens[p]; i++) {
            int bit;
            crc ^= parts[p][i];
            for (bit = 0; bit < 8; bit++) {
                uint32_t mask = -(crc & 1u);
                crc = (crc >> 1) ^ (0xedb88320u & mask);
            }
        }
    }
    return ~crc;
}
