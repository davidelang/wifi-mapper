#include <arpa/inet.h>
#include <errno.h>
#include <linux/filter.h>
#include <linux/if_ether.h>
#include <poll.h>
#include <signal.h>
#include <stdio.h>
#include <sys/prctl.h>
#include <sys/socket.h>
#include <unistd.h>

/* IPv4 header at offset 0 (SOCK_DGRAM). UDP source or dest port 67 or 68 only. */
static struct sock_filter dhcp_bpf[] = {
    BPF_STMT(BPF_LD | BPF_B | BPF_ABS, 9),
    BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, IPPROTO_UDP, 0, 10),
    BPF_STMT(BPF_LD | BPF_H | BPF_ABS, 6),
    BPF_JUMP(BPF_JMP | BPF_JSET | BPF_K, 0x1fff, 8, 0),
    BPF_STMT(BPF_LDX | BPF_B | BPF_MSH, 0),
    BPF_STMT(BPF_LD | BPF_H | BPF_IND, 0),
    BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, 67, 4, 0),
    BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, 68, 3, 0),
    BPF_STMT(BPF_LD | BPF_H | BPF_IND, 2),
    BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, 67, 1, 0),
    BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, 68, 0, 1),
    BPF_STMT(BPF_RET | BPF_K, 0xffff),
    BPF_STMT(BPF_RET | BPF_K, 0),
};

/* UDP 67 and 68 only. The app starts this process with su. It opens no packet socket. */
int main(void) {
    unsigned char buf[2048];
    struct sock_fprog prog;
    int fd = socket(AF_PACKET, SOCK_DGRAM, htons(ETH_P_IP));
    struct pollfd fds[2];
    if (fd < 0) return 1;
    prog.len = sizeof dhcp_bpf / sizeof dhcp_bpf[0];
    prog.filter = dhcp_bpf;
    if (setsockopt(fd, SOL_SOCKET, SO_ATTACH_FILTER, &prog, sizeof prog) < 0) return 1;
    prctl(PR_SET_PDEATHSIG, SIGTERM);
    fds[0].fd = fd;
    fds[0].events = POLLIN;
    fds[1].fd = STDIN_FILENO;
    fds[1].events = POLLIN | POLLHUP;
    for (;;) {
        int pr = poll(fds, 2, -1);
        unsigned char vihl, proto;
        unsigned ihl, sport, dport, ulen, pay, i;
        if (pr < 0) {
            if (errno == EINTR) continue;
            return 1;
        }
        if (fds[0].revents & POLLIN) {
            ssize_t n = recv(fd, buf, sizeof buf, 0);
            if (n < 0) {
                if (errno == EINTR) continue;
                return 1;
            }
            if (n < 28) continue;
            vihl = buf[0];
            if ((vihl >> 4) != 4) continue;
            ihl = (vihl & 0x0f) * 4;
            proto = buf[9];
            if (ihl < 20 || proto != IPPROTO_UDP || n < (ssize_t)(ihl + 8)) continue;
            if ((((buf[6] & 0x1f) << 8) | buf[7]) != 0) continue;
            sport = (buf[ihl] << 8) | buf[ihl + 1];
            dport = (buf[ihl + 2] << 8) | buf[ihl + 3];
            if (sport != 67 && sport != 68 && dport != 67 && dport != 68) continue;
            ulen = (buf[ihl + 4] << 8) | buf[ihl + 5];
            if (ulen < 8) continue;
            pay = ulen - 8;
            if ((ssize_t)(ihl + 8 + pay) > n) pay = (unsigned)(n - ihl - 8);
            for (i = 0; i < pay; i++) {
                if (printf("%02x", buf[ihl + 8 + i]) < 0) return 0;
            }
            if (pay > 0 && printf("\n") < 0) return 0;
            fflush(stdout);
        }
        if (fds[1].revents & (POLLIN | POLLHUP | POLLERR | POLLNVAL)) {
            unsigned char one;
            ssize_t n = read(STDIN_FILENO, &one, 1);
            if (n <= 0) return 0;
        }
    }
}
