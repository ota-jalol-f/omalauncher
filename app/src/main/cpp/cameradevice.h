#ifndef OMA_CAMERADEVICE_H
#define OMA_CAMERADEVICE_H

#include <stdint.h>

struct camera_picture {
    const uint8_t *y, *u, *v;
    int width, height, y_row, uv_row, uv_step, rotation;
};

struct camera_hooks {
    void (*started)(int camera, int width, int height, int fps);
    void (*stopped)(int camera);
};

int camera_listen(const char *path, int minor, const char *name, const int *sizes, int size_count);
void camera_set_hooks(struct camera_hooks hooks);
void camera_picture(int camera, const struct camera_picture *picture);

#endif
