#include "walk_engine.h"

#include <string.h>

/* Triple buffer. The reader copies one slot into caller memory. No lock is shared with the writer. */
enum { POS_FIELDS = 16 };

static struct {
    uint32_t seq;
    double fields[POS_FIELDS];
} slots[3];

static uint32_t published;

void walk_pos_publish(const double *fields, int n) {
    uint32_t cur = __atomic_load_n(&published, __ATOMIC_ACQUIRE);
    uint32_t next = (cur + 1) % 3;
    int i;
    if (n > POS_FIELDS) n = POS_FIELDS;
    if (n < 0) n = 0;
    __atomic_store_n(&slots[next].seq, slots[next].seq + 1, __ATOMIC_RELEASE);
    for (i = 0; i < n; i++) slots[next].fields[i] = fields[i];
    for (; i < POS_FIELDS; i++) slots[next].fields[i] = 0;
    __atomic_store_n(&slots[next].seq, slots[next].seq + 1, __ATOMIC_RELEASE);
    __atomic_store_n(&published, next, __ATOMIC_RELEASE);
}

void walk_pos_read(double *fields, int n) {
    uint32_t seq1, seq2;
    uint32_t idx;
    int spins = 0;
    int i;
    if (n > POS_FIELDS) n = POS_FIELDS;
    if (n < 0) n = 0;
    do {
        idx = __atomic_load_n(&published, __ATOMIC_ACQUIRE);
        seq1 = __atomic_load_n(&slots[idx].seq, __ATOMIC_ACQUIRE);
        if (seq1 & 1u) {
            if (++spins > 1000) break;
            continue;
        }
        for (i = 0; i < n; i++) fields[i] = slots[idx].fields[i];
        __atomic_thread_fence(__ATOMIC_ACQUIRE);
        seq2 = __atomic_load_n(&slots[idx].seq, __ATOMIC_ACQUIRE);
    } while (seq1 != seq2 || (seq2 & 1u));
}
