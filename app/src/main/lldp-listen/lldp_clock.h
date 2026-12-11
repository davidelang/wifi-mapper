#ifndef LLDP_CLOCK_H
#define LLDP_CLOCK_H

#include <stdint.h>

struct pollfd;

uint64_t lldp_mono_ms(void);
int lldp_poll(struct pollfd *fds, int n, int ms);

#endif
