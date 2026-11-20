#include "walk_engine.h"

#include <pthread.h>
#include <string.h>

/* Triple buffer. Writers share one mutex. The reader copies one slot and does not take that mutex. */
enum { POS_FIELDS = 16 };

static pthread_mutex_t pos_write_mu = PTHREAD_MUTEX_INITIALIZER;

static struct {
    uint32_t seq;
    double fields[POS_FIELDS];
} slots[3];

static uint32_t published;
static int churn;

void walk_pos_publish(const double *fields, int n) {
    pthread_mutex_lock(&pos_write_mu);
    uint32_t cur = __atomic_load_n(&published, __ATOMIC_ACQUIRE);
    uint32_t next = (cur + 1) % 3;
    uint32_t odd;
    int i;
    if (n > POS_FIELDS) n = POS_FIELDS;
    if (n < 0) n = 0;
    odd = slots[next].seq + 1;
    if ((odd & 1u) == 0) odd++;
    __atomic_store_n(&slots[next].seq, odd, __ATOMIC_RELAXED);
    __atomic_thread_fence(__ATOMIC_RELEASE);
    for (i = 0; i < n; i++) slots[next].fields[i] = fields[i];
    for (; i < POS_FIELDS; i++) slots[next].fields[i] = 0;
    __atomic_store_n(&slots[next].seq, odd + 1, __ATOMIC_RELEASE);
    __atomic_store_n(&published, next, __ATOMIC_RELEASE);
    pthread_mutex_unlock(&pos_write_mu);
}

int walk_pos_read(double *fields, int n) {
    uint32_t seq1, seq2;
    uint32_t idx;
    int spins = 0;
    int i;
    double local[POS_FIELDS];
    if (n > POS_FIELDS) n = POS_FIELDS;
    if (n < 0) n = 0;
    while (spins <= 1000) {
        idx = __atomic_load_n(&published, __ATOMIC_ACQUIRE);
        seq1 = __atomic_load_n(&slots[idx].seq, __ATOMIC_ACQUIRE);
        if ((seq1 & 1u) == 0) {
            for (i = 0; i < n; i++) local[i] = slots[idx].fields[i];
            if (churn) __atomic_store_n(&slots[idx].seq, seq1 + 2, __ATOMIC_RELEASE);
            __atomic_thread_fence(__ATOMIC_ACQUIRE);
            seq2 = __atomic_load_n(&slots[idx].seq, __ATOMIC_ACQUIRE);
            if (seq1 == seq2 && (seq2 & 1u) == 0) {
                for (i = 0; i < n; i++) fields[i] = local[i];
                return 1;
            }
        }
        spins++;
    }
    return 0;
}

void walk_pos_test_churn(void) { churn = 1; }

void walk_pos_test_stuck(void) {
    uint32_t idx = __atomic_load_n(&published, __ATOMIC_ACQUIRE);
    uint32_t seq = __atomic_load_n(&slots[idx].seq, __ATOMIC_RELAXED);
    if ((seq & 1u) == 0) seq++;
    __atomic_store_n(&slots[idx].seq, seq, __ATOMIC_RELEASE);
}

void walk_pos_test_repair(void) {
    uint32_t idx;
    uint32_t seq;
    churn = 0;
    idx = __atomic_load_n(&published, __ATOMIC_ACQUIRE);
    seq = __atomic_load_n(&slots[idx].seq, __ATOMIC_RELAXED);
    if (seq & 1u) __atomic_store_n(&slots[idx].seq, seq + 1, __ATOMIC_RELEASE);
}
