#include <arpa/inet.h>
#include <errno.h>
#include <linux/if_packet.h>
#include <net/if.h>
#include <poll.h>
#include <signal.h>
#include <stdio.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/socket.h>
#include <time.h>
#include <unistd.h>

/* LLDP multicast 01:80:c2:00:00:0e. Membership is per interface. */
static const unsigned char lldp_mc[6] = {0x01, 0x80, 0xc2, 0x00, 0x00, 0x0e};

static unsigned joined[256];
static unsigned njoined;

static int already_joined(unsigned ifindex) {
    unsigned i;
    for (i = 0; i < njoined; i++) {
        if (joined[i] == ifindex) return 1;
    }
    return 0;
}

/* Failed joins are not remembered, so an interface that appears later is tried again. */
static void join_all(int fd) {
    struct if_nameindex *list = if_nameindex();
    struct if_nameindex *it;
    if (!list) return;
    for (it = list; it->if_index != 0; it++) {
        struct packet_mreq mreq;
        if (already_joined(it->if_index)) continue;
        memset(&mreq, 0, sizeof mreq);
        mreq.mr_ifindex = (int)it->if_index;
        mreq.mr_type = PACKET_MR_MULTICAST;
        mreq.mr_alen = 6;
        memcpy(mreq.mr_address, lldp_mc, 6);
        if (setsockopt(fd, SOL_PACKET, PACKET_ADD_MEMBERSHIP, &mreq, sizeof mreq) != 0) continue;
        if (njoined < sizeof joined / sizeof joined[0]) joined[njoined++] = it->if_index;
    }
    if_freenameindex(list);
}

static int due_now(struct timespec *due) {
    struct timespec now;
    if (clock_gettime(CLOCK_MONOTONIC, &now) != 0) return 0;
    if (now.tv_sec < due->tv_sec || (now.tv_sec == due->tv_sec && now.tv_nsec < due->tv_nsec)) return 0;
    *due = now;
    due->tv_sec += 1;
    return 1;
}

static int print_frame(unsigned ifindex, const unsigned char *mac, const unsigned char *buf, ssize_t n) {
    char name[IF_NAMESIZE];
    ssize_t i;
    if (if_indextoname(ifindex, name) == NULL) {
        if (printf("%u", ifindex) < 0) return 0;
    } else if (printf("%s", name) < 0) {
        return 0;
    }
    if (printf(" %02x:%02x:%02x:%02x:%02x:%02x ", mac[0], mac[1], mac[2], mac[3], mac[4], mac[5]) < 0) return 0;
    for (i = 0; i < n; i++) {
        if (printf("%02x", buf[i]) < 0) return 0;
    }
    if (printf("\n") < 0) return 0;
    fflush(stdout);
    return 1;
}

/* Reads ethertype 0x88cc only. The app starts this process with su. */
int main(void) {
    unsigned char buf[2048];
    int fd = socket(AF_PACKET, SOCK_DGRAM, htons(0x88cc));
    struct pollfd fds[2];
    struct timespec due;
    int have_clock;
    if (fd < 0) return 1;
    prctl(PR_SET_PDEATHSIG, SIGTERM);
    join_all(fd);
    have_clock = clock_gettime(CLOCK_MONOTONIC, &due) == 0;
    if (have_clock) due.tv_sec += 1;
    fds[0].fd = fd;
    fds[0].events = POLLIN;
    fds[1].fd = STDIN_FILENO;
    fds[1].events = POLLIN | POLLHUP;
    for (;;) {
        int pr;
        /* One second between membership polls, even when frames keep arriving. */
        if (have_clock && due_now(&due)) join_all(fd);
        pr = poll(fds, 2, 1000);
        if (pr < 0) {
            if (errno == EINTR) continue;
            return 1;
        }
        if (pr == 0 && !have_clock) join_all(fd);
        if (fds[0].revents & POLLIN) {
            struct sockaddr_ll addr;
            socklen_t alen = sizeof addr;
            ssize_t n;
            memset(&addr, 0, sizeof addr);
            n = recvfrom(fd, buf, sizeof buf, 0, (struct sockaddr *)&addr, &alen);
            if (n < 0) {
                if (errno == EINTR) continue;
                return 1;
            }
            if (addr.sll_halen >= 6) {
                if (!print_frame((unsigned)addr.sll_ifindex, addr.sll_addr, buf, n)) return 0;
            }
        }
        if (fds[1].revents & (POLLIN | POLLHUP | POLLERR | POLLNVAL)) {
            unsigned char one;
            ssize_t n = read(STDIN_FILENO, &one, 1);
            if (n <= 0) return 0;
        }
    }
}
