#include <netinet/in.h>
#include <netinet/tcp.h>
#include <string.h>
#include <sys/socket.h>
#include <unistd.h>
#include "device_wire.h"
#include "deviceio.h"

int device_pair(int ends[2]) {
    struct sockaddr_in at = {.sin_family = AF_INET, .sin_addr.s_addr = htonl(INADDR_LOOPBACK)}, peer, own;
    socklen_t n = sizeof at, m = sizeof peer, k = sizeof own;
    int door = socket(AF_INET, SOCK_STREAM | SOCK_CLOEXEC, 0), little = 1024, one = 1;
    setsockopt(door, SOL_SOCKET, SO_RCVBUF, &little, sizeof little);
    ends[0] = socket(AF_INET, SOCK_STREAM | SOCK_CLOEXEC, 0);
    ends[1] = -1;
    if (door >= 0 && ends[0] >= 0 && bind(door, (struct sockaddr *) &at, n) == 0 && listen(door, 4) == 0 && getsockname(door, (struct sockaddr *) &at, &n) == 0 && connect(ends[0], (struct sockaddr *) &at, n) == 0 &&
        getsockname(ends[0], (struct sockaddr *) &own, &k) == 0) {
        for (int i = 0; i < 4 && ends[1] < 0; i++) {
            ends[1] = accept4(door, (struct sockaddr *) &peer, &m, SOCK_CLOEXEC);
            if (ends[1] >= 0 && peer.sin_port != own.sin_port) {
                close(ends[1]);
                ends[1] = -1;
            }
        }
    }
    if (door >= 0) close(door);
    if (ends[1] >= 0) {
        static const char nothing[2048];
        setsockopt(ends[0], SOL_SOCKET, SO_SNDBUF, &little, sizeof little);
        setsockopt(ends[0], IPPROTO_TCP, TCP_NODELAY, &one, sizeof one);
        setsockopt(ends[0], IPPROTO_TCP, TCP_NOTSENT_LOWAT, &one, sizeof one);
        struct linger at_once = {.l_onoff = 1};
        setsockopt(ends[0], SOL_SOCKET, SO_LINGER, &at_once, sizeof at_once);
        while (send(ends[0], nothing, sizeof nothing, MSG_DONTWAIT | MSG_NOSIGNAL) > 0) {}
        return ntohs(own.sin_port);
    }
    if (ends[0] >= 0) close(ends[0]);
    return -1;
}

void device_mark(int guest_end, int major, int minor) {
    int one = 1, mark = DEVICE_MARK, number = major, shifted = minor + 1;
    setsockopt(guest_end, IPPROTO_TCP, TCP_USER_TIMEOUT, &mark, sizeof mark);
    setsockopt(guest_end, IPPROTO_TCP, TCP_KEEPIDLE, &shifted, sizeof shifted);
    setsockopt(guest_end, IPPROTO_TCP, TCP_KEEPINTVL, &number, sizeof number);
    setsockopt(guest_end, IPPROTO_TCP, TCP_KEEPCNT, &one, sizeof one);
}

void device_reply(int sock, int result, const void *body, uint32_t size, int fd) {
    struct device_answer a = {result, size};
    struct iovec parts[2] = {{&a, sizeof a}, {(void *) body, size}};
    union {
        struct cmsghdr head;
        char room[CMSG_SPACE(sizeof(int))];
    } control;
    struct msghdr m = {.msg_iov = parts, .msg_iovlen = 2};
    if (fd >= 0) {
        m.msg_control = control.room;
        m.msg_controllen = sizeof control.room;
        struct cmsghdr *c = CMSG_FIRSTHDR(&m);
        *c = (struct cmsghdr) {.cmsg_level = SOL_SOCKET, .cmsg_type = SCM_RIGHTS, .cmsg_len = CMSG_LEN(sizeof fd)};
        memcpy(CMSG_DATA(c), &fd, sizeof fd);
    }
    sendmsg(sock, &m, MSG_NOSIGNAL);
}
