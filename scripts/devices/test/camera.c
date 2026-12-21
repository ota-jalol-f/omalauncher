#include <pthread.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include "cameradevice.h"

#define W 1080
#define H 1920

static atomic_int running[2];
static uint8_t luma[W * H], chroma_u[W * H / 4], chroma_v[W * H / 4];

static void *shoot(void *arg) {
    int camera = (int) (long) arg, n = 0;
    while (running[camera]) {
        for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) luma[y * W + x] = (uint8_t) (y < H / 2 ? (x < W / 2 ? 40 : 120) : (x < W / 2 ? 200 : 250));
        for (int i = 0; i < W * H / 4; i++) chroma_u[i] = 90, chroma_v[i] = (uint8_t) (160 + n % 40);
        struct camera_picture p = {luma, chroma_u, chroma_v, W, H, W, W / 2, 1, 90};
        clock_t t = clock();
        camera_picture(camera, &p);
        if (n++ % 30 == 0) fprintf(stderr, "camera %d: frame %d took %.1f ms\n", camera, n, (clock() - t) * 1000.0 / CLOCKS_PER_SEC);
        usleep(33000);
    }
    return NULL;
}

static void started(int camera, int width, int height, int fps) {
    fprintf(stderr, "camera %d started at %dx%d %d fps\n", camera, width, height, fps);
    running[camera] = 1;
    pthread_t t;
    pthread_create(&t, NULL, shoot, (void *) (long) camera);
    pthread_detach(t);
}

static void stopped(int camera) {
    fprintf(stderr, "camera %d stopped\n", camera);
    running[camera] = 0;
}

int main(int argc, char **argv) {
    (void) argc;
    static const int sizes[] = {640, 480, 1280, 720, 1920, 1080};
    char path[256];
    camera_set_hooks((struct camera_hooks) {started, stopped});
    snprintf(path, sizeof path, "%s/video0", argv[1]);
    if (!camera_listen(path, 0, "Front camera", sizes, 3)) return 1;
    snprintf(path, sizeof path, "%s/video1", argv[1]);
    if (!camera_listen(path, 1, "Back camera", sizes, 3)) return 1;
    for (;;) pause();
}
