#ifndef OMA_DEVICE_WIRE_H
#define OMA_DEVICE_WIRE_H

#include <stdint.h>

#define DEVICE_MARK 0x564c3256
#define DEVICE_ROOM 4096
#define DEVICE_PLANES 4
#define DEVICE_MAP_FROM 0xf0000000u

enum { DEVICE_OPEN = 1, DEVICE_IOCTL, DEVICE_MMAP };

struct device_ask {
    uint32_t op, command, key, size;
    uint64_t offset, length;
};

struct device_answer {
    int32_t result;
    uint32_t size;
};

struct device_frame {
    uint32_t index, flags, sequence, planes;
    int64_t seconds, micros;
    uint32_t used[DEVICE_PLANES];
    uint32_t spare[4];
};

#endif
