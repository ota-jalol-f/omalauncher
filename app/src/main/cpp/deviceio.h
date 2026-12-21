#ifndef OMA_DEVICEIO_H
#define OMA_DEVICEIO_H

#include <stdint.h>

int device_pair(int ends[2]);
void device_mark(int guest_end, int major, int minor);
void device_reply(int sock, int result, const void *body, uint32_t size, int fd);

#endif
