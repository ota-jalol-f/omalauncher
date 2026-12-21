#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <linux/videodev2.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <sys/sysmacros.h>
#include <sys/socket.h>
#include <sys/syscall.h>
#include <sys/un.h>
#include <unistd.h>
#include "device_wire.h"

static int option(int fd, int name) {
    int v = 0;
    socklen_t n = sizeof v;
    return getsockopt(fd, IPPROTO_TCP, name, &v, &n) == 0 ? v : -1;
}

static int served(int fd) { return option(fd, TCP_USER_TIMEOUT) == DEVICE_MARK; }

static int ask(const char *host, const struct device_ask *q, void *body, uint32_t room, uint32_t *back, int *given) {
    struct sockaddr_un at = {.sun_family = AF_UNIX};
    snprintf(at.sun_path, sizeof at.sun_path, "%s", host);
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

static void host_of(int fd, char *host, size_t room) { snprintf(host, room, "%s/video%d", getenv("VIDEO_DIR"), option(fd, TCP_KEEPIDLE) - 1); }

static uint32_t key_of(int fd) {
    struct sockaddr_in own;
    socklen_t n = sizeof own;
    getsockname(fd, (struct sockaddr *) &own, &n);
    return ntohs(own.sin_port);
}

static int open_any(const char *path, int flags, int mode) {
    if (strncmp(path, "/dev/video", 10) != 0) return (int) syscall(SYS_openat, AT_FDCWD, path, flags, mode);
    char host[256];
    snprintf(host, sizeof host, "%s/%s", getenv("VIDEO_DIR"), path + 5);
    if (access(host, F_OK) != 0) return errno = ENOENT, -1;
    struct device_ask q = {.op = DEVICE_OPEN, .offset = (uint64_t) flags};
    int fd = -1, r = ask(host, &q, NULL, 0, NULL, &fd);
    if (r < 0 || fd < 0) return errno = r < 0 ? -r : EIO, -1;
    if (flags & O_NONBLOCK) fcntl(fd, F_SETFL, fcntl(fd, F_GETFL) | O_NONBLOCK);
    return fd;
}

#define OPENER(name) int name(const char *path, int flags, ...) { va_list a; va_start(a, flags); int mode = flags & O_CREAT ? va_arg(a, int) : 0; va_end(a); return open_any(path, flags, mode); }
OPENER(open)
OPENER(open64)
OPENER(__open_2)
OPENER(__open64_2)

int openat(int dir, const char *path, int flags, ...) {
    va_list a;
    va_start(a, flags);
    int mode = flags & O_CREAT ? va_arg(a, int) : 0;
    va_end(a);
    if (path[0] == '/') return open_any(path, flags, mode);
    return (int) syscall(SYS_openat, dir, path, flags, mode);
}
int openat64(int dir, const char *path, int flags, ...) __attribute__((alias("openat")));


static int streaming[65536];

static int take_frame(int fd, struct v4l2_buffer *b) {
    struct device_frame f;
    ssize_t r = recv(fd, &f, sizeof f, MSG_DONTWAIT);
    if (r < 0 && errno == EAGAIN && streaming[key_of(fd)] && !(fcntl(fd, F_GETFL) & O_NONBLOCK)) r = recv(fd, &f, sizeof f, MSG_WAITALL);
    if (r == 0) return -ENODEV;
    if (r < 0) return -errno;
    b->index = f.index;
    b->flags = f.flags;
    b->field = V4L2_FIELD_NONE;
    b->timestamp.tv_sec = f.seconds;
    b->timestamp.tv_usec = f.micros;
    b->sequence = f.sequence;
    b->bytesused = f.used[0];
    if (f.length) {
        b->length = f.length;
        b->m.offset = f.offset;
    }
    return 0;
}

int ioctl(int fd, unsigned long request, ...) {
    va_list a;
    va_start(a, request);
    void *arg = va_arg(a, void *);
    va_end(a);
    if (!served(fd)) return (int) syscall(SYS_ioctl, fd, request, arg);
    uint32_t command = (uint32_t) request, size = _IOC_SIZE(command);
    if (size > 512) return errno = ENOTTY, -1;
    if (size && !arg) return errno = EFAULT, -1;
    if (command == VIDIOC_DQBUF && ((struct v4l2_buffer *) arg)->type == V4L2_BUF_TYPE_VIDEO_CAPTURE) {
        int r = take_frame(fd, arg);
        if (r != -EAGAIN) return r < 0 ? (errno = -r, -1) : 0;
        if (streaming[key_of(fd)]) return errno = EAGAIN, -1;
    }
    char body[DEVICE_ROOM], host[256];
    memcpy(body, arg, size);
    host_of(fd, host, sizeof host);
    struct device_ask q = {.op = DEVICE_IOCTL, .command = command, .key = key_of(fd), .size = size};
    uint32_t back = 0;
    int r = ask(host, &q, body, sizeof body, &back, NULL);
    if (back >= size && size) memcpy(arg, body, size);
    if (r == 0 && (command == VIDIOC_STREAMON || command == VIDIOC_STREAMOFF)) streaming[key_of(fd)] = command == VIDIOC_STREAMON;
    if (r == 0 && command == VIDIOC_STREAMOFF) {
        struct device_frame stale;
        while (recv(fd, &stale, sizeof stale, MSG_DONTWAIT) > 0) {}
    }
    return r < 0 ? (errno = -r, -1) : r;
}

void *mmap(void *to, size_t length, int prot, int flags, int fd, off_t offset) {
    if (fd < 0 || !served(fd)) return (void *) syscall(SYS_mmap, to, length, prot, flags, fd, offset);
    char host[256];
    host_of(fd, host, sizeof host);
    struct device_ask q = {.op = DEVICE_MMAP, .key = key_of(fd), .offset = (uint64_t) offset, .length = length};
    int memory = -1, r = ask(host, &q, NULL, 0, NULL, &memory);
    if (r < 0 || memory < 0) return errno = r < 0 ? -r : EINVAL, MAP_FAILED;
    void *at = (void *) syscall(SYS_mmap, to, length, prot, flags, memory, 0);
    close(memory);
    return at;
}
void *mmap64(void *to, size_t length, int prot, int flags, int fd, off_t offset) { return mmap(to, length, prot, flags, fd, offset); }

static int faked(int fd, struct stat *st) {
    if (fd < 0 || !served(fd)) return 0;
    st->st_mode = S_IFCHR | 0660;
    st->st_rdev = makedev(81, option(fd, TCP_KEEPIDLE) - 1);
    return 1;
}

int fstat(int fd, struct stat *st) {
    int r = (int) syscall(SYS_fstat, fd, st);
    if (r == 0) faked(fd, st);
    return r;
}
int fstat64(int fd, struct stat64 *st) { return fstat(fd, (struct stat *) st); }

int fstatat(int dir, const char *path, struct stat *st, int flags) {
    int r = (int) syscall(SYS_newfstatat, dir, path, st, flags);
    if (r == 0 && (flags & AT_EMPTY_PATH) && path[0] == 0) faked(dir, st);
    return r;
}
int fstatat64(int dir, const char *path, struct stat64 *st, int flags) { return fstatat(dir, path, (struct stat *) st, flags); }

ssize_t read(int fd, void *to, size_t n) {
    if (served(fd)) return errno = EINVAL, -1;
    return syscall(SYS_read, fd, to, n);
}

ssize_t write(int fd, const void *from, size_t n) {
    if (served(fd)) return errno = EINVAL, -1;
    return syscall(SYS_write, fd, from, n);
}
