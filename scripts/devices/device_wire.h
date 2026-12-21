#ifndef OMA_DEVICE_WIRE_H
#define OMA_DEVICE_WIRE_H

#include <stdint.h>

#define DEVICE_MARK 0x564c3256
#define DEVICE_ROOM 4096
#define DEVICE_PLANES 4
#define DEVICE_MAP_FROM 0xf0000000u
#define SOUND_MAP_FROM 0x80000000u
#define SOUND_MARK 60

enum { DEVICE_OPEN = 1, DEVICE_IOCTL, DEVICE_MMAP, DEVICE_FRAME };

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
    uint32_t length, offset, spare[2];
};

#endif
