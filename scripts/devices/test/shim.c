#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/un.h>
#include <unistd.h>
#include "device_wire.h"

static const char *const names[] = {"controlC0", "pcmC0D0p", "pcmC0D0c"};

static int kind_of(int fd) {
    int mark = (int) syscall(SYS_fcntl, fd, F_GETSIG) - SOUND_MARK;
    return mark >= 0 && mark < 3 ? mark : -1;
}

static int ask(int kind, const struct device_ask *q, void *body, uint32_t room, uint32_t *back, int *given) {
    struct sockaddr_un at = {.sun_family = AF_UNIX};
    snprintf(at.sun_path, sizeof at.sun_path, "%s/%s", getenv("SOUND_DIR"), names[kind]);
    int s = (int) syscall(SYS_socket, AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, 0);
    if (s < 0 || connect(s, (struct sockaddr *) &at, sizeof at) != 0) return -EIO;
    struct device_answer answer = {0};
    struct iovec out[2] = {{(void *) q, sizeof *q}, {body, q->size}}, in[2] = {{&answer, sizeof answer}, {body, room}};
    struct msghdr m = {.msg_iov = out, .msg_iovlen = 2};
    char control[CMSG_SPACE(sizeof(int))];
    sendmsg(s, &m, MSG_NOSIGNAL);
    m = (struct msghdr) {.msg_iov = in, .msg_iovlen = 2, .msg_control = control, .msg_controllen = sizeof control};
    ssize_t n = recvmsg(s, &m, MSG_CMSG_CLOEXEC);
    close(s);
    if (n < (ssize_t) sizeof answer) return -EIO;
    if (back) *back = answer.size;
    struct cmsghdr *c = CMSG_FIRSTHDR(&m);
    int got = -1;
    if (c && c->cmsg_type == SCM_RIGHTS) memcpy(&got, CMSG_DATA(c), sizeof got);
    if (given) *given = got;
    else if (got >= 0) close(got);
    return answer.result;
}

static uint32_t key(int fd) {
    struct stat st;
    syscall(SYS_newfstatat, fd, "", &st, AT_EMPTY_PATH);
    return (uint32_t) (st.st_ino & 0x7fffffff);
}

static void unready(int fd, int kind) {
    char token[8];
    struct pollfd p = {fd, kind == 1 ? POLLOUT : POLLIN, 0};
    if (kind == 0 || syscall(SYS_poll, &p, 1, 0) <= 0 || !(p.revents & p.events)) return;
    if (kind == 1) syscall(SYS_write, fd, "x", 1);
    else syscall(SYS_read, fd, token, sizeof token);
}

static int played(const char *path) {
    if (strncmp(path, "/dev/snd/", 9) != 0) return -1;
    for (int i = 0; i < 3; i++) if (strcmp(path + 9, names[i]) == 0) return i;
    return -1;
}

static int open_any(const char *path, int flags, int mode) {
    int kind = played(path);
    if (kind < 0) return (int) syscall(SYS_openat, AT_FDCWD, path, flags, mode);
    struct device_ask q = {.op = DEVICE_OPEN, .offset = (uint64_t) flags};
    int fd = -1, r = ask(kind, &q, NULL, 0, NULL, &fd);
    if (r < 0) return errno = -r, -1;
    if (flags & O_NONBLOCK) fcntl(fd, F_SETFL, fcntl(fd, F_GETFL) | O_NONBLOCK);
    return fd;
}

#define OPENER(name) int name(const char *path, int flags, ...) { va_list a; va_start(a, flags); int mode = flags & O_CREAT ? va_arg(a, int) : 0; va_end(a); return open_any(path, flags, mode); }
OPENER(open)
OPENER(open64)
OPENER(__open_2)
OPENER(__open64_2)

static int transfer(int fd, int kind, uint32_t command, long *x) {
    struct device_ask q = {.op = DEVICE_FRAME, .key = key(fd)};
    int frame = ask(kind, &q, NULL, 0, NULL, NULL);
    if (frame < 0) return frame;
    long left = x[2], done = 0;
    char *at = (char *) x[1];
    int out = kind == 2, waits = !(fcntl(fd, F_GETFL) & O_NONBLOCK);
    while (left > 0) {
        char body[DEVICE_ROOM];
        long n = (DEVICE_ROOM - 64) / frame;
        if (n > left) n = left;
        if (!out) memcpy(body, at, (size_t) (n * frame));
        unready(fd, kind);
        uint32_t back;
        q = (struct device_ask) {.op = DEVICE_IOCTL, .command = command, .key = key(fd), .size = (uint32_t) (n * frame)};
        int r = ask(kind, &q, body, sizeof body, &back, NULL);
        if (r == -EAGAIN && waits) {
            struct pollfd p = {fd, out ? POLLIN : POLLOUT, 0};
            poll(&p, 1, -1);
            continue;
        }
        if (r < 0) {
            if (!done) return r;
            break;
        }
        if (out) memcpy(at, body, (size_t) r * (size_t) frame);
        at += r * frame;
        left -= r;
        done += r;
    }
    x[0] = done;
    return 0;
}

int ioctl(int fd, unsigned long request, ...) {
    va_list a;
    va_start(a, request);
    void *arg = va_arg(a, void *);
    va_end(a);
    uint32_t command = (uint32_t) request, size = command >> 16 & 0x3fff, which = command & 0xff;
    int kind = (command >> 8 & 0xff) == 'A' || (command >> 8 & 0xff) == 'U' ? kind_of(fd) : -1;
    if (kind < 0) return (int) syscall(SYS_ioctl, fd, request, arg);
    if (kind && (which == 0x50 || which == 0x51)) {
        int r = transfer(fd, kind, command, arg);
        return r < 0 ? (errno = -r, -1) : r;
    }
    if (kind && which == 0x22) return unready(fd, kind), 0;
    char body[DEVICE_ROOM];
    while (1) {
        memcpy(body, size == 4 && (which == 0x45 || which == 0x60) ? (void *) &arg : arg, size);
        unready(fd, kind);
        struct device_ask q = {.op = DEVICE_IOCTL, .command = command, .key = key(fd), .size = size};
        uint32_t back = 0;
        int r = ask(kind, &q, body, sizeof body, &back, NULL);
        if (kind && which == 0x44 && r == -EAGAIN && !(fcntl(fd, F_GETFL) & O_NONBLOCK)) {
            struct pollfd p = {fd, POLLOUT, 0};
            poll(&p, 1, 1000);
            continue;
        }
        if (back && back <= size && which != 0x45) memcpy(arg, body, back);
        return r < 0 ? (errno = -r, -1) : r;
    }
}

void *mmap(void *to, size_t size, int prot, int flags, int fd, off_t offset) {
    int kind = fd >= 0 && (uint32_t) offset >= SOUND_MAP_FROM ? kind_of(fd) : -1;
    if (kind <= 0) return (void *) syscall(SYS_mmap, to, size, prot, flags, fd, offset);
    struct device_ask q = {.op = DEVICE_MMAP, .key = key(fd), .offset = (uint64_t) offset, .length = size};
    int memory = -1, r = ask(kind, &q, NULL, 0, NULL, &memory);
    if (r < 0) return errno = -r, MAP_FAILED;
    void *at = (void *) syscall(SYS_mmap, to, size, prot, flags, memory, (long) r);
    close(memory);
    return at;
}
void *mmap64(void *to, size_t size, int prot, int flags, int fd, off_t offset) { return mmap(to, size, prot, flags, fd, offset); }
