#include <arpa/inet.h>
#include <errno.h>
#include <poll.h>
#include <signal.h>
#include <stdio.h>
#include <sys/prctl.h>
#include <sys/socket.h>
#include <unistd.h>

/* Reads ethertype 0x88cc only. The app starts this process with su. */
int main(void) {
    unsigned char buf[2048];
    int fd = socket(AF_PACKET, SOCK_DGRAM, htons(0x88cc));
    struct pollfd fds[2];
    if (fd < 0) return 1;
    prctl(PR_SET_PDEATHSIG, SIGTERM);
    fds[0].fd = fd;
    fds[0].events = POLLIN;
    fds[1].fd = STDIN_FILENO;
    fds[1].events = POLLIN | POLLHUP;
    for (;;) {
        int pr = poll(fds, 2, -1);
        if (pr < 0) {
            if (errno == EINTR) continue;
            return 1;
        }
        if (fds[0].revents & POLLIN) {
            ssize_t n = recv(fd, buf, sizeof buf, 0);
            ssize_t i;
            if (n < 0) {
                if (errno == EINTR) continue;
                return 1;
            }
            for (i = 0; i < n; i++) {
                if (printf("%02x", buf[i]) < 0) return 0;
            }
            if (n > 0 && printf("\n") < 0) return 0;
            fflush(stdout);
        }
        if (fds[1].revents & (POLLIN | POLLHUP | POLLERR | POLLNVAL)) {
            unsigned char one;
            ssize_t n = read(STDIN_FILENO, &one, 1);
            if (n <= 0) return 0;
        }
    }
}
