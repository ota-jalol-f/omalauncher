#include <android/hardware_buffer.h>
#include <android/hardware_buffer_jni.h>
#include <android/log.h>
#include <android/native_window_jni.h>
#include <android/surface_control.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <linux/ioctl.h>
#include <poll.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <time.h>
#include <unistd.h>
#define VK_USE_PLATFORM_ANDROID_KHR
#include <vulkan/vulkan.h>

#define TAG "gpuframes"
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define FN(name) Java_dev_omalauncher_wayland_GpuFrames_##name
#define SLOTS 4
#define NO_SLOT (-1)
#define TAKEN_DOWN (-2)
#define MAX_LAYERS 64
#define FENCE_WAIT_MS 500
#define SLOT_WAIT_MS 200
#define COPY_WAIT_NS 2000000000ull

struct sync_file_request {
    uint32_t flags;
    int32_t fd;
};
#define DMABUF_EXPORT_SYNC_FILE _IOWR('b', 2, struct sync_file_request)
#define DMABUF_IMPORT_SYNC_FILE _IOW('b', 3, struct sync_file_request)
#define DMABUF_SYNC_READ 1u
#define ALIGNED(n, to) (((n) + (to) - 1) & ~((uint64_t) (to) - 1))
#define QCOM_COMPRESSED_MODIFIER 0x0500000000000001ull

static struct {
    VkPhysicalDevice phys;
    VkDevice dev;
    VkQueue queue;
    uint32_t family;
    VkPhysicalDeviceMemoryProperties mem;
    PFN_vkGetMemoryFdPropertiesKHR fdProps;
    PFN_vkGetAndroidHardwareBufferPropertiesANDROID ahbProps;
} gpu;
static pthread_once_t once = PTHREAD_ONCE_INIT;
static pthread_mutex_t queueLock = PTHREAD_MUTEX_INITIALIZER;
static int ready;
static atomic_int fenceLogged;

typedef struct {
    VkBuffer buffer;
    VkDeviceMemory memory;
    int fd;
    int width, height;
    uint32_t stride, offset;
    int bgra;
} Import;

typedef struct {
    int version, numFds, numInts;
    int data[];
} Handle;

typedef struct Frame {
    atomic_int refs;
    AHardwareBuffer *ahb;
    int fd;
    int width, height;
    uint32_t stride;
    uint64_t modifier;
    int uses, retired;
    ino_t inode;
    struct Frame *next;
} Frame;

typedef struct {
    AHardwareBuffer *ahb;
    VkImage image;
    VkDeviceMemory memory;
    int busy;
    int releaseFd;
} Slot;

typedef struct {
    atomic_int refs;
    pthread_mutex_t lock;
    pthread_cond_t freed;
    int width, height, opaque, mapped;
    Frame *frame;
    int frameNew;
    Slot slots[SLOTS];
    int latest, shown;
    VkCommandPool pool;
    VkCommandBuffer cmd;
    VkFence fence;
    VkImage mid;
    VkDeviceMemory midMemory;
} Store;

typedef struct {
    atomic_int refs;
    ASurfaceControl *surface;
} Control;

typedef struct {
    Store *store;
    Control *control;
    int seen;
    int slot;
    Frame *frame;
} Shown;

typedef struct {
    ANativeWindow *window;
    Shown shown[MAX_LAYERS];
    int count;
} Layers;

typedef struct {
    Control *control;
    Store *store;
    int previous;
    Frame *frame;
} Swap;

typedef struct {
    int count;
    Swap swaps[MAX_LAYERS * 2];
} Swaps;

static int has(const VkExtensionProperties *list, uint32_t n, const char *name) {
    for (uint32_t i = 0; i < n; i++) if (!strcmp(list[i].extensionName, name)) return 1;
    return 0;
}

static void start(void) {
    VkApplicationInfo app = {.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO, .apiVersion = VK_API_VERSION_1_1};
    VkInstanceCreateInfo ici = {.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO, .pApplicationInfo = &app};
    VkInstance instance;
    if (vkCreateInstance(&ici, NULL, &instance) != VK_SUCCESS) return;
    uint32_t n = 1;
    if (vkEnumeratePhysicalDevices(instance, &n, &gpu.phys) < 0 || n == 0) return;
    static const char *const wanted[] = {
        "VK_KHR_external_memory_fd",
        "VK_EXT_external_memory_dma_buf",
        "VK_EXT_queue_family_foreign",
        "VK_ANDROID_external_memory_android_hardware_buffer",
    };
    uint32_t count = 0;
    vkEnumerateDeviceExtensionProperties(gpu.phys, NULL, &count, NULL);
    VkExtensionProperties *list = calloc(count, sizeof(*list));
    if (!list) return;
    vkEnumerateDeviceExtensionProperties(gpu.phys, NULL, &count, list);
    int missing = 0;
    for (size_t i = 0; i < sizeof(wanted) / sizeof(*wanted); i++) if (!has(list, count, wanted[i])) {
        LOGI("no %s", wanted[i]);
        missing = 1;
    }
    free(list);
    if (missing) return;
    VkQueueFamilyProperties families[16];
    uint32_t nf = 16;
    vkGetPhysicalDeviceQueueFamilyProperties(gpu.phys, &nf, families);
    gpu.family = UINT32_MAX;
    for (uint32_t i = 0; i < nf && gpu.family == UINT32_MAX; i++) if (families[i].queueFlags & VK_QUEUE_GRAPHICS_BIT) gpu.family = i;
    if (gpu.family == UINT32_MAX) return;
    float priority = 1.0f;
    VkDeviceQueueCreateInfo qci = {.sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO, .queueFamilyIndex = gpu.family, .queueCount = 1, .pQueuePriorities = &priority};
    VkDeviceCreateInfo dci = {
        .sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO,
        .queueCreateInfoCount = 1,
        .pQueueCreateInfos = &qci,
        .enabledExtensionCount = sizeof(wanted) / sizeof(*wanted),
        .ppEnabledExtensionNames = wanted,
    };
    if (vkCreateDevice(gpu.phys, &dci, NULL, &gpu.dev) != VK_SUCCESS) return;
    vkGetDeviceQueue(gpu.dev, gpu.family, 0, &gpu.queue);
    vkGetPhysicalDeviceMemoryProperties(gpu.phys, &gpu.mem);
    gpu.fdProps = (PFN_vkGetMemoryFdPropertiesKHR) vkGetDeviceProcAddr(gpu.dev, "vkGetMemoryFdPropertiesKHR");
    gpu.ahbProps = (PFN_vkGetAndroidHardwareBufferPropertiesANDROID) vkGetDeviceProcAddr(gpu.dev, "vkGetAndroidHardwareBufferPropertiesANDROID");
    ready = gpu.fdProps && gpu.ahbProps;
}

JNIEXPORT jboolean JNICALL FN(available)(JNIEnv *env, jclass cls) {
    pthread_once(&once, start);
    return ready != 0;
}

static int memory_type(uint32_t bits, VkMemoryPropertyFlags want) {
    for (uint32_t i = 0; i < gpu.mem.memoryTypeCount; i++) if ((bits & (1u << i)) && (gpu.mem.memoryTypes[i].propertyFlags & want) == want) return (int) i;
    return -1;
}

static void import_free(Import *in) {
    if (!in) return;
    if (in->buffer) vkDestroyBuffer(gpu.dev, in->buffer, NULL);
    if (in->memory) vkFreeMemory(gpu.dev, in->memory, NULL);
    if (in->fd >= 0) close(in->fd);
    free(in);
}

JNIEXPORT jlong JNICALL FN(bufferImport)(JNIEnv *env, jclass cls, jint fd, jint width, jint height, jint offset, jint stride, jboolean bgra) {
    off_t size = lseek(fd, 0, SEEK_END);
    if (size < 0 || stride % 4 || offset % 4 || (uint64_t) offset + (uint64_t) stride * height > (uint64_t) size) {
        LOGW("a buffer %dx%d stride %d offset %d doesn't fit its %lld bytes", width, height, stride, offset, (long long) size);
        close(fd);
        return 0;
    }
    Import *in = calloc(1, sizeof(Import));
    if (!in) {
        close(fd);
        return 0;
    }
    *in = (Import) {.fd = fd, .width = width, .height = height, .stride = (uint32_t) stride, .offset = (uint32_t) offset, .bgra = bgra};
    VkExternalMemoryBufferCreateInfo external = {.sType = VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_BUFFER_CREATE_INFO, .handleTypes = VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT};
    VkBufferCreateInfo bci = {.sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO, .pNext = &external, .size = (VkDeviceSize) size, .usage = VK_BUFFER_USAGE_TRANSFER_SRC_BIT};
    VkMemoryFdPropertiesKHR props = {.sType = VK_STRUCTURE_TYPE_MEMORY_FD_PROPERTIES_KHR};
    VkResult r = vkCreateBuffer(gpu.dev, &bci, NULL, &in->buffer);
    if (r == VK_SUCCESS) r = gpu.fdProps(gpu.dev, VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT, fd, &props);
    int own = -1;
    if (r == VK_SUCCESS) {
        VkMemoryRequirements need;
        vkGetBufferMemoryRequirements(gpu.dev, in->buffer, &need);
        int type = memory_type(props.memoryTypeBits & need.memoryTypeBits, 0);
        own = dup(fd);
        VkImportMemoryFdInfoKHR from = {.sType = VK_STRUCTURE_TYPE_IMPORT_MEMORY_FD_INFO_KHR, .handleType = VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT, .fd = own};
        VkMemoryAllocateInfo mai = {.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO, .pNext = &from, .allocationSize = (VkDeviceSize) size, .memoryTypeIndex = (uint32_t) type};
        r = type < 0 ? VK_ERROR_FEATURE_NOT_PRESENT : vkAllocateMemory(gpu.dev, &mai, NULL, &in->memory);
        if (r == VK_SUCCESS) own = -1;
    }
    if (r == VK_SUCCESS) r = vkBindBufferMemory(gpu.dev, in->buffer, in->memory, 0);
    if (own >= 0) close(own);
    if (r != VK_SUCCESS) {
        LOGW("can't import a %dx%d dma-buf: %d", width, height, r);
        import_free(in);
        return 0;
    }
    return (jlong) (intptr_t) in;
}

JNIEXPORT void JNICALL FN(bufferFree)(JNIEnv *env, jclass cls, jlong ptr) {
    import_free((Import *) (intptr_t) ptr);
}

static void wait_fd(int fd) {
    struct pollfd p = {.fd = fd, .events = POLLIN};
    int r;
    do r = poll(&p, 1, FENCE_WAIT_MS); while (r < 0 && errno == EINTR);
}

static JavaVM *vm;
static jclass framesClass;
static jmethodID releasedMethod;
static pthread_mutex_t frameLock = PTHREAD_MUTEX_INITIALIZER;

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *loaded, void *reserved) {
    vm = loaded;
    JNIEnv *env;
    if ((*vm)->GetEnv(vm, (void **) &env, JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
    jclass found = (*env)->FindClass(env, "dev/omalauncher/wayland/GpuFrames");
    if (!found) return JNI_ERR;
    framesClass = (*env)->NewGlobalRef(env, found);
    releasedMethod = (*env)->GetStaticMethodID(env, framesClass, "released", "(J)V");
    return releasedMethod ? JNI_VERSION_1_6 : JNI_ERR;
}

static Frame *frames;
static pthread_mutex_t framesLock = PTHREAD_MUTEX_INITIALIZER;

static void frame_unref(Frame *f) {
    if (!f) return;
    pthread_mutex_lock(&framesLock);
    int last = atomic_fetch_sub(&f->refs, 1) == 1;
    for (Frame **at = &frames; last && *at; at = &(*at)->next) if (*at == f) {
        *at = f->next;
        break;
    }
    pthread_mutex_unlock(&framesLock);
    if (!last) return;
    AHardwareBuffer_release(f->ahb);
    close(f->fd);
    free(f);
}

static void frame_released(Frame *f) {
    JNIEnv *env;
    if ((*vm)->GetEnv(vm, (void **) &env, JNI_VERSION_1_6) != JNI_OK && (*vm)->AttachCurrentThreadAsDaemon(vm, &env, NULL) != JNI_OK) return;
    (*env)->CallStaticVoidMethod(env, framesClass, releasedMethod, (jlong) (intptr_t) f);
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
}

static void frame_change(Frame *f, int uses, int retired) {
    pthread_mutex_lock(&frameLock);
    f->uses += uses;
    if (retired >= 0) f->retired = retired;
    int done = f->retired && f->uses == 0;
    if (done) f->retired = 0;
    pthread_mutex_unlock(&frameLock);
    if (done) frame_released(f);
}

static const Handle *handle_of(AHardwareBuffer *ahb) {
    static const Handle *(*get)(const AHardwareBuffer *);
    if (!get) get = (const Handle *(*)(const AHardwareBuffer *)) dlsym(RTLD_DEFAULT, "AHardwareBuffer_getNativeHandle");
    return get ? get(ahb) : NULL;
}

#define QCOM_ALLOC_UBWC AHARDWAREBUFFER_USAGE_VENDOR_0

static uint64_t compressed_size(uint32_t width, uint32_t height) {
    uint64_t tiles = ALIGNED(ALIGNED((uint64_t) (width + 15) / 16, 64) * ALIGNED((uint64_t) (height + 3) / 4, 16), 4096);
    return tiles + ALIGNED(ALIGNED((uint64_t) width, 64) * 4 * ALIGNED((uint64_t) height, 16), 4096);
}

static Frame *frame_with(AHardwareBuffer_Desc desc, uint64_t usage, int compressed) {
    desc.usage |= usage;
    AHardwareBuffer *ahb;
    if (AHardwareBuffer_allocate(&desc, &ahb) != 0) return NULL;
    const Handle *h = handle_of(ahb);
    int fits = h && h->numFds > 0 && (!compressed || (uint64_t) lseek(h->data[0], 0, SEEK_END) == compressed_size(desc.width, desc.height));
    Frame *f = fits ? calloc(1, sizeof(Frame)) : NULL;
    if (!f) {
        AHardwareBuffer_release(ahb);
        return NULL;
    }
    AHardwareBuffer_describe(ahb, &desc);
    atomic_init(&f->refs, 1);
    f->ahb = ahb;
    f->fd = fcntl(h->data[0], F_DUPFD_CLOEXEC, 0);
    f->width = (int) desc.width;
    f->height = (int) desc.height;
    f->stride = desc.stride * 4;
    f->modifier = compressed ? QCOM_COMPRESSED_MODIFIER : 0;
    struct stat st;
    if (fstat(f->fd, &st) == 0) f->inode = st.st_ino;
    pthread_mutex_lock(&framesLock);
    f->next = frames;
    frames = f;
    pthread_mutex_unlock(&framesLock);
    return f;
}

JNIEXPORT jlong JNICALL FN(frameOf)(JNIEnv *env, jclass cls, jint fd, jint width, jint height) {
    struct stat st;
    if (fstat(fd, &st) != 0) return 0;
    pthread_mutex_lock(&framesLock);
    Frame *f = frames;
    while (f && !(f->inode == st.st_ino && f->width == width && f->height == height)) f = f->next;
    if (f) atomic_fetch_add(&f->refs, 1);
    pthread_mutex_unlock(&framesLock);
    return (jlong) (intptr_t) f;
}

JNIEXPORT jlong JNICALL FN(frameCreate)(JNIEnv *env, jclass cls, jint width, jint height, jint format, jboolean compressed) {
    AHardwareBuffer_Desc desc = {
        .width = (uint32_t) width,
        .height = (uint32_t) height,
        .layers = 1,
        .format = (uint32_t) format,
        .usage = AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE | AHARDWAREBUFFER_USAGE_GPU_COLOR_OUTPUT | AHARDWAREBUFFER_USAGE_COMPOSER_OVERLAY,
    };
    int rgba = format == AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM || format == AHARDWAREBUFFER_FORMAT_R8G8B8X8_UNORM;
    Frame *f = rgba && compressed ? frame_with(desc, QCOM_ALLOC_UBWC, 1) : NULL;
    if (!f) f = frame_with(desc, AHARDWAREBUFFER_USAGE_CPU_READ_RARELY, 0);
    if (f) LOGI("frame %dx%d format %d stride %u %s", width, height, format, f->stride, f->modifier ? "compressed" : "linear");
    return (jlong) (intptr_t) f;
}

JNIEXPORT jint JNICALL FN(frameShare)(JNIEnv *env, jclass cls, jlong ptr, jlongArray jlayout) {
    Frame *f = (Frame *) (intptr_t) ptr;
    jlong layout[2] = {f->stride, (jlong) f->modifier};
    (*env)->SetLongArrayRegion(env, jlayout, 0, 2, layout);
    return dup(f->fd);
}

JNIEXPORT void JNICALL FN(frameFree)(JNIEnv *env, jclass cls, jlong ptr) {
    frame_unref((Frame *) (intptr_t) ptr);
}

JNIEXPORT void JNICALL FN(storeFrame)(JNIEnv *env, jclass cls, jlong ptr, jlong jframe) {
    Store *s = (Store *) (intptr_t) ptr;
    Frame *f = (Frame *) (intptr_t) jframe;
    atomic_fetch_add(&f->refs, 1);
    frame_change(f, 0, 0);
    pthread_mutex_lock(&s->lock);
    Frame *old = s->frame;
    s->frame = f;
    s->frameNew = 1;
    pthread_mutex_unlock(&s->lock);
    if (!old) return;
    if (old != f) frame_change(old, 0, 1);
    frame_unref(old);
}

static void store_unref(Store *s) {
    if (atomic_fetch_sub(&s->refs, 1) != 1) return;
    if (s->frame) {
        frame_change(s->frame, 0, 1);
        frame_unref(s->frame);
    }
    for (int i = 0; i < SLOTS; i++) {
        Slot *slot = &s->slots[i];
        if (slot->image) vkDestroyImage(gpu.dev, slot->image, NULL);
        if (slot->memory) vkFreeMemory(gpu.dev, slot->memory, NULL);
        if (slot->ahb) AHardwareBuffer_release(slot->ahb);
        if (slot->releaseFd >= 0) close(slot->releaseFd);
    }
    if (s->mid) vkDestroyImage(gpu.dev, s->mid, NULL);
    if (s->midMemory) vkFreeMemory(gpu.dev, s->midMemory, NULL);
    if (s->fence) vkDestroyFence(gpu.dev, s->fence, NULL);
    if (s->pool) vkDestroyCommandPool(gpu.dev, s->pool, NULL);
    pthread_cond_destroy(&s->freed);
    pthread_mutex_destroy(&s->lock);
    free(s);
}

JNIEXPORT jlong JNICALL FN(storeCreate)(JNIEnv *env, jclass cls, jint width, jint height, jboolean opaque, jboolean mapped) {
    Store *s = calloc(1, sizeof(Store));
    if (!s) return 0;
    atomic_init(&s->refs, 1);
    pthread_mutex_init(&s->lock, NULL);
    pthread_cond_init(&s->freed, NULL);
    s->width = width;
    s->height = height;
    s->opaque = opaque;
    s->mapped = mapped;
    s->latest = s->shown = -1;
    for (int i = 0; i < SLOTS; i++) s->slots[i].releaseFd = -1;
    if (mapped) return (jlong) (intptr_t) s;
    VkCommandPoolCreateInfo cpi = {.sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO, .flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT, .queueFamilyIndex = gpu.family};
    VkFenceCreateInfo fci = {.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
    int ok = vkCreateCommandPool(gpu.dev, &cpi, NULL, &s->pool) == VK_SUCCESS && vkCreateFence(gpu.dev, &fci, NULL, &s->fence) == VK_SUCCESS;
    if (ok) {
        VkCommandBufferAllocateInfo cai = {.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO, .commandPool = s->pool, .level = VK_COMMAND_BUFFER_LEVEL_PRIMARY, .commandBufferCount = 1};
        ok = vkAllocateCommandBuffers(gpu.dev, &cai, &s->cmd) == VK_SUCCESS;
    }
    if (!ok) {
        store_unref(s);
        return 0;
    }
    return (jlong) (intptr_t) s;
}

JNIEXPORT void JNICALL FN(storeFree)(JNIEnv *env, jclass cls, jlong ptr) {
    if (ptr) store_unref((Store *) (intptr_t) ptr);
}

static int slot_ready(Store *s, Slot *slot) {
    if (slot->ahb) return 1;
    AHardwareBuffer_Desc desc = {
        .width = (uint32_t) s->width,
        .height = (uint32_t) s->height,
        .layers = 1,
        .format = AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM,
        .usage = AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE | AHARDWAREBUFFER_USAGE_COMPOSER_OVERLAY |
                 (s->mapped ? AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN : AHARDWAREBUFFER_USAGE_GPU_COLOR_OUTPUT),
    };
    if (AHardwareBuffer_allocate(&desc, &slot->ahb) != 0) {
        slot->ahb = NULL;
        return 0;
    }
    if (s->mapped) return 1;
    VkAndroidHardwareBufferFormatPropertiesANDROID format = {.sType = VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_FORMAT_PROPERTIES_ANDROID};
    VkAndroidHardwareBufferPropertiesANDROID props = {.sType = VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_PROPERTIES_ANDROID, .pNext = &format};
    VkResult r = gpu.ahbProps(gpu.dev, slot->ahb, &props);
    VkExternalMemoryImageCreateInfo external = {.sType = VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_IMAGE_CREATE_INFO, .handleTypes = VK_EXTERNAL_MEMORY_HANDLE_TYPE_ANDROID_HARDWARE_BUFFER_BIT_ANDROID};
    VkImageCreateInfo ici = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO,
        .pNext = &external,
        .imageType = VK_IMAGE_TYPE_2D,
        .format = VK_FORMAT_R8G8B8A8_UNORM,
        .extent = {(uint32_t) s->width, (uint32_t) s->height, 1},
        .mipLevels = 1,
        .arrayLayers = 1,
        .samples = VK_SAMPLE_COUNT_1_BIT,
        .tiling = VK_IMAGE_TILING_OPTIMAL,
        .usage = VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT,
    };
    if (r == VK_SUCCESS) r = vkCreateImage(gpu.dev, &ici, NULL, &slot->image);
    if (r == VK_SUCCESS) {
        VkMemoryDedicatedAllocateInfo dedicated = {.sType = VK_STRUCTURE_TYPE_MEMORY_DEDICATED_ALLOCATE_INFO, .image = slot->image};
        VkImportAndroidHardwareBufferInfoANDROID from = {.sType = VK_STRUCTURE_TYPE_IMPORT_ANDROID_HARDWARE_BUFFER_INFO_ANDROID, .pNext = &dedicated, .buffer = slot->ahb};
        int type = memory_type(props.memoryTypeBits, 0);
        VkMemoryAllocateInfo mai = {.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO, .pNext = &from, .allocationSize = props.allocationSize, .memoryTypeIndex = (uint32_t) type};
        r = type < 0 ? VK_ERROR_FEATURE_NOT_PRESENT : vkAllocateMemory(gpu.dev, &mai, NULL, &slot->memory);
    }
    if (r == VK_SUCCESS) r = vkBindImageMemory(gpu.dev, slot->image, slot->memory, 0);
    if (r == VK_SUCCESS) return 1;
    LOGW("can't draw into a %dx%d hardware buffer: %d", s->width, s->height, r);
    if (slot->image) vkDestroyImage(gpu.dev, slot->image, NULL);
    if (slot->memory) vkFreeMemory(gpu.dev, slot->memory, NULL);
    AHardwareBuffer_release(slot->ahb);
    *slot = (Slot) {.releaseFd = -1};
    return 0;
}

static int mid_ready(Store *s) {
    if (s->mid) return 1;
    VkImageCreateInfo ici = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO,
        .imageType = VK_IMAGE_TYPE_2D,
        .format = VK_FORMAT_B8G8R8A8_UNORM,
        .extent = {(uint32_t) s->width, (uint32_t) s->height, 1},
        .mipLevels = 1,
        .arrayLayers = 1,
        .samples = VK_SAMPLE_COUNT_1_BIT,
        .tiling = VK_IMAGE_TILING_OPTIMAL,
        .usage = VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT,
    };
    if (vkCreateImage(gpu.dev, &ici, NULL, &s->mid) != VK_SUCCESS) return 0;
    VkMemoryRequirements need;
    vkGetImageMemoryRequirements(gpu.dev, s->mid, &need);
    int type = memory_type(need.memoryTypeBits, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
    VkMemoryAllocateInfo mai = {.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO, .allocationSize = need.size, .memoryTypeIndex = (uint32_t) type};
    if (type >= 0 && vkAllocateMemory(gpu.dev, &mai, NULL, &s->midMemory) == VK_SUCCESS && vkBindImageMemory(gpu.dev, s->mid, s->midMemory, 0) == VK_SUCCESS) return 1;
    vkDestroyImage(gpu.dev, s->mid, NULL);
    s->mid = VK_NULL_HANDLE;
    return 0;
}

static int take_slot(Store *s) {
    struct timespec until;
    clock_gettime(CLOCK_REALTIME, &until);
    until.tv_nsec += SLOT_WAIT_MS * 1000000L;
    until.tv_sec += until.tv_nsec / 1000000000L;
    until.tv_nsec %= 1000000000L;
    pthread_mutex_lock(&s->lock);
    int found = -1, waited = 0;
    while (found < 0 && !waited) {
        for (int i = 0; i < SLOTS && found < 0; i++) if (i != s->latest && i != s->shown && !s->slots[i].busy) found = i;
        if (found < 0 && pthread_cond_timedwait(&s->freed, &s->lock, &until) != 0) waited = 1;
    }
    int fence = -1;
    if (found >= 0) {
        s->slots[found].busy = 1;
        fence = s->slots[found].releaseFd;
        s->slots[found].releaseFd = -1;
    }
    pthread_mutex_unlock(&s->lock);
    if (fence >= 0) {
        wait_fd(fence);
        close(fence);
    }
    return found;
}

static void give_slot(Store *s, int slot, int written) {
    pthread_mutex_lock(&s->lock);
    s->slots[slot].busy = 0;
    if (written) s->latest = slot;
    pthread_cond_signal(&s->freed);
    pthread_mutex_unlock(&s->lock);
}

static void await_client(int dmabuf) {
    struct sync_file_request ask = {.flags = DMABUF_SYNC_READ, .fd = -1};
    int r = ioctl(dmabuf, DMABUF_EXPORT_SYNC_FILE, &ask);
    if (!atomic_exchange(&fenceLogged, 1)) LOGI("client fences: %s", r == 0 ? "yes" : strerror(errno));
    if (r != 0 || ask.fd < 0) return;
    wait_fd(ask.fd);
    close(ask.fd);
}

static VkImageMemoryBarrier barrier(VkImage image, VkImageLayout from, VkImageLayout to, VkAccessFlags before, VkAccessFlags after, uint32_t toFamily) {
    return (VkImageMemoryBarrier) {
        .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
        .srcAccessMask = before,
        .dstAccessMask = after,
        .oldLayout = from,
        .newLayout = to,
        .srcQueueFamilyIndex = toFamily == VK_QUEUE_FAMILY_IGNORED ? VK_QUEUE_FAMILY_IGNORED : gpu.family,
        .dstQueueFamilyIndex = toFamily,
        .image = image,
        .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1},
    };
}

JNIEXPORT jboolean JNICALL FN(storeTake)(JNIEnv *env, jclass cls, jlong ptr, jlong jbuffer) {
    Store *s = (Store *) (intptr_t) ptr;
    Import *in = (Import *) (intptr_t) jbuffer;
    int n = take_slot(s);
    if (n < 0) return JNI_FALSE;
    Slot *slot = &s->slots[n];
    if (!slot_ready(s, slot) || (in->bgra && !mid_ready(s))) {
        give_slot(s, n, 0);
        return JNI_FALSE;
    }
    await_client(in->fd);
    VkCommandBufferBeginInfo begin = {.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO, .flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT};
    vkResetCommandBuffer(s->cmd, 0);
    vkBeginCommandBuffer(s->cmd, &begin);
    VkBufferMemoryBarrier acquire = {
        .sType = VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER,
        .dstAccessMask = VK_ACCESS_TRANSFER_READ_BIT,
        .srcQueueFamilyIndex = VK_QUEUE_FAMILY_FOREIGN_EXT,
        .dstQueueFamilyIndex = gpu.family,
        .buffer = in->buffer,
        .size = VK_WHOLE_SIZE,
    };
    VkImage first = in->bgra ? s->mid : slot->image;
    VkImageMemoryBarrier before[2] = {
        barrier(slot->image, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 0, VK_ACCESS_TRANSFER_WRITE_BIT, VK_QUEUE_FAMILY_IGNORED),
        barrier(s->mid, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 0, VK_ACCESS_TRANSFER_WRITE_BIT, VK_QUEUE_FAMILY_IGNORED),
    };
    vkCmdPipelineBarrier(s->cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, 0, NULL, 1, &acquire, in->bgra ? 2 : 1, before);
    VkBufferImageCopy copy = {
        .bufferOffset = in->offset,
        .bufferRowLength = in->stride / 4,
        .imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1},
        .imageExtent = {(uint32_t) s->width, (uint32_t) s->height, 1},
    };
    vkCmdCopyBufferToImage(s->cmd, in->buffer, first, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &copy);
    if (in->bgra) {
        VkImageMemoryBarrier turn = barrier(s->mid, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, VK_ACCESS_TRANSFER_WRITE_BIT, VK_ACCESS_TRANSFER_READ_BIT, VK_QUEUE_FAMILY_IGNORED);
        vkCmdPipelineBarrier(s->cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, 0, NULL, 0, NULL, 1, &turn);
        VkImageBlit blit = {
            .srcSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1},
            .srcOffsets = {{0, 0, 0}, {s->width, s->height, 1}},
            .dstSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1},
            .dstOffsets = {{0, 0, 0}, {s->width, s->height, 1}},
        };
        vkCmdBlitImage(s->cmd, s->mid, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, slot->image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &blit, VK_FILTER_NEAREST);
    }
    VkImageMemoryBarrier hand = barrier(slot->image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_GENERAL, VK_ACCESS_TRANSFER_WRITE_BIT, 0, VK_QUEUE_FAMILY_FOREIGN_EXT);
    vkCmdPipelineBarrier(s->cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, 0, 0, NULL, 0, NULL, 1, &hand);
    VkResult r = vkEndCommandBuffer(s->cmd);
    VkSubmitInfo submit = {.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO, .commandBufferCount = 1, .pCommandBuffers = &s->cmd};
    if (r == VK_SUCCESS) {
        vkResetFences(gpu.dev, 1, &s->fence);
        pthread_mutex_lock(&queueLock);
        r = vkQueueSubmit(gpu.queue, 1, &submit, s->fence);
        pthread_mutex_unlock(&queueLock);
    }
    if (r == VK_SUCCESS) r = vkWaitForFences(gpu.dev, 1, &s->fence, VK_TRUE, COPY_WAIT_NS);
    if (r != VK_SUCCESS) LOGW("copying a frame failed: %d", r);
    give_slot(s, n, r == VK_SUCCESS);
    return r == VK_SUCCESS;
}

typedef struct {
    int width, height;
    int translucent;
    uint32_t px[];
} Pixels;

JNIEXPORT jboolean JNICALL FN(storePixels)(JNIEnv *env, jclass cls, jlong ptr, jlong jpixels) {
    Store *s = (Store *) (intptr_t) ptr;
    const Pixels *from = (const Pixels *) (intptr_t) jpixels;
    if (!from || from->width != s->width || from->height != s->height) return JNI_FALSE;
    int n = take_slot(s);
    if (n < 0) return JNI_FALSE;
    Slot *slot = &s->slots[n];
    void *bits = NULL;
    AHardwareBuffer_Desc desc;
    int ok = slot_ready(s, slot) && AHardwareBuffer_lock(slot->ahb, AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN, -1, NULL, &bits) == 0;
    if (ok) {
        AHardwareBuffer_describe(slot->ahb, &desc);
        for (int y = 0; y < s->height; y++) memcpy((uint32_t *) bits + (size_t) y * desc.stride, from->px + (size_t) y * s->width, (size_t) s->width * 4);
        AHardwareBuffer_unlock(slot->ahb, NULL);
    }
    give_slot(s, n, ok);
    return ok != 0;
}

JNIEXPORT jobject JNICALL FN(storeBuffer)(JNIEnv *env, jclass cls, jlong ptr) {
    Store *s = (Store *) (intptr_t) ptr;
    pthread_mutex_lock(&s->lock);
    int n = s->shown >= 0 ? s->shown : s->latest;
    AHardwareBuffer *ahb = s->frame ? s->frame->ahb : n >= 0 ? s->slots[n].ahb : NULL;
    jobject out = ahb ? AHardwareBuffer_toHardwareBuffer(env, ahb) : NULL;
    pthread_mutex_unlock(&s->lock);
    return out;
}

JNIEXPORT jlong JNICALL FN(layersCreate)(JNIEnv *env, jclass cls, jobject surface) {
    Layers *l = calloc(1, sizeof(Layers));
    if (!l) return 0;
    l->window = ANativeWindow_fromSurface(env, surface);
    if (!l->window) {
        free(l);
        return 0;
    }
    return (jlong) (intptr_t) l;
}

static void control_unref(Control *c) {
    if (atomic_fetch_sub(&c->refs, 1) != 1) return;
    ASurfaceControl_release(c->surface);
    free(c);
}

static Control *control_create(ANativeWindow *window) {
    Control *c = calloc(1, sizeof(Control));
    if (!c) return NULL;
    atomic_init(&c->refs, 1);
    c->surface = ASurfaceControl_createFromWindow(window, "linux-frame");
    if (c->surface) return c;
    free(c);
    return NULL;
}

static void swapped(void *context, ASurfaceTransactionStats *stats) {
    Swaps *all = context;
    for (int i = 0; i < all->count; i++) {
        Swap *swap = &all->swaps[i];
        Store *s = swap->store;
        int fence = swap->previous != TAKEN_DOWN && (swap->frame || swap->previous >= 0) ? ASurfaceTransactionStats_getPreviousReleaseFenceFd(stats, swap->control->surface) : -1;
        if (swap->frame) {
            if (fence >= 0) {
                struct sync_file_request give = {.flags = DMABUF_SYNC_READ, .fd = fence};
                if (ioctl(swap->frame->fd, DMABUF_IMPORT_SYNC_FILE, &give) != 0) wait_fd(fence);
                close(fence);
            }
            frame_change(swap->frame, -1, -1);
            frame_unref(swap->frame);
        } else if (swap->previous >= 0) {
            pthread_mutex_lock(&s->lock);
            Slot *slot = &s->slots[swap->previous];
            if (slot->releaseFd >= 0) close(slot->releaseFd);
            slot->releaseFd = fence;
            slot->busy = 0;
            pthread_cond_signal(&s->freed);
            pthread_mutex_unlock(&s->lock);
        }
        control_unref(swap->control);
        store_unref(s);
    }
    free(all);
}

static void drop(ASurfaceTransaction *t, Swaps *swaps, Shown *shown) {
    ASurfaceTransaction_setVisibility(t, shown->control->surface, ASURFACE_TRANSACTION_VISIBILITY_HIDE);
    ASurfaceTransaction_reparent(t, shown->control->surface, NULL);
    swaps->swaps[swaps->count++] = (Swap) {.control = shown->control, .store = shown->store, .previous = TAKEN_DOWN, .frame = shown->frame};
}


JNIEXPORT jboolean JNICALL FN(layersShow)(JNIEnv *env, jclass cls, jlong ptr, jlongArray jstores, jintArray jplaces, jint count) {
    const int parts = 8;
    Layers *l = (Layers *) (intptr_t) ptr;
    if (count > MAX_LAYERS) count = MAX_LAYERS;
    jlong stores[MAX_LAYERS];
    jint places[MAX_LAYERS * 8];
    (*env)->GetLongArrayRegion(env, jstores, 0, count, stores);
    (*env)->GetIntArrayRegion(env, jplaces, 0, count * parts, places);
    Swaps *swaps = calloc(1, sizeof(Swaps));
    ASurfaceTransaction *t = ASurfaceTransaction_create();
    if (!swaps || !t) {
        free(swaps);
        if (t) ASurfaceTransaction_delete(t);
        return JNI_FALSE;
    }
    for (int i = 0; i < l->count; i++) l->shown[i].seen = 0;
    int ok = 1;
    for (int i = 0; i < count; i++) {
        Store *s = (Store *) (intptr_t) stores[i];
        Shown *at = NULL;
        for (int j = 0; j < l->count && !at; j++) if (l->shown[j].store == s) at = &l->shown[j];
        if (at) at->seen = 1;
    }
    int kept = 0;
    for (int i = 0; i < l->count; i++) {
        if (l->shown[i].seen) {
            l->shown[kept++] = l->shown[i];
        } else {
            drop(t, swaps, &l->shown[i]);
        }
    }
    l->count = kept;
    for (int i = 0; i < count; i++) {
        Store *s = (Store *) (intptr_t) stores[i];
        Shown *at = NULL;
        for (int j = 0; j < l->count && !at; j++) if (l->shown[j].store == s) at = &l->shown[j];
        if (!at) {
            Control *control = control_create(l->window);
            if (!control) {
                ok = 0;
                continue;
            }
            at = &l->shown[l->count++];
            atomic_fetch_add(&s->refs, 1);
            *at = (Shown) {.store = s, .control = control, .seen = 1, .slot = -1};
        }
        pthread_mutex_lock(&s->lock);
        Frame *frame = s->frame && (s->frameNew || !at->frame) ? s->frame : NULL;
        if (frame) {
            s->frameNew = 0;
            atomic_fetch_add(&frame->refs, 2);
        }
        int visible = s->frame || s->latest >= 0;
        int next = s->frame ? -1 : s->latest;
        int previous = at->slot;
        int swap = next >= 0 && next != previous;
        if (swap) {
            s->shown = at->slot = next;
            if (previous >= 0) s->slots[previous].busy = 1;
        }
        pthread_mutex_unlock(&s->lock);
        if (swap) {
            ASurfaceTransaction_setBuffer(t, at->control->surface, s->slots[next].ahb, -1);
            ASurfaceTransaction_setBufferTransparency(t, at->control->surface, s->opaque ? ASURFACE_TRANSACTION_TRANSPARENCY_OPAQUE : ASURFACE_TRANSACTION_TRANSPARENCY_TRANSLUCENT);
            atomic_fetch_add(&at->control->refs, 1);
            atomic_fetch_add(&s->refs, 1);
            swaps->swaps[swaps->count++] = (Swap) {.control = at->control, .store = s, .previous = previous};
        }
        if (frame) {
            struct sync_file_request ask = {.flags = DMABUF_SYNC_READ, .fd = -1};
            if (ioctl(frame->fd, DMABUF_EXPORT_SYNC_FILE, &ask) != 0) ask.fd = -1;
            frame_change(frame, 1, -1);
            ASurfaceTransaction_setBuffer(t, at->control->surface, frame->ahb, ask.fd);
            ASurfaceTransaction_setBufferTransparency(t, at->control->surface, s->opaque ? ASURFACE_TRANSACTION_TRANSPARENCY_OPAQUE : ASURFACE_TRANSACTION_TRANSPARENCY_TRANSLUCENT);
            atomic_fetch_add(&at->control->refs, 1);
            atomic_fetch_add(&s->refs, 1);
            swaps->swaps[swaps->count++] = (Swap) {.control = at->control, .store = s, .previous = NO_SLOT, .frame = at->frame};
            at->frame = frame;
            frame_unref(frame);
        }
        const jint *place = places + i * parts;
        ARect source = {place[0], place[1], place[2], place[3]};
        ARect target = {place[4], place[5], place[6], place[7]};
        ASurfaceTransaction_setGeometry(t, at->control->surface, &source, &target, ANATIVEWINDOW_TRANSFORM_IDENTITY);
        ASurfaceTransaction_setZOrder(t, at->control->surface, i + 1);
        ASurfaceTransaction_setVisibility(t, at->control->surface, visible ? ASURFACE_TRANSACTION_VISIBILITY_SHOW : ASURFACE_TRANSACTION_VISIBILITY_HIDE);
    }
    if (swaps->count > 0) ASurfaceTransaction_setOnComplete(t, swaps, swapped);
    else free(swaps);
    ASurfaceTransaction_apply(t);
    ASurfaceTransaction_delete(t);
    return ok != 0;
}

JNIEXPORT void JNICALL FN(layersFree)(JNIEnv *env, jclass cls, jlong ptr) {
    Layers *l = (Layers *) (intptr_t) ptr;
    if (!l) return;
    ASurfaceTransaction *t = ASurfaceTransaction_create();
    Swaps *swaps = calloc(1, sizeof(Swaps));
    for (int i = 0; i < l->count && swaps; i++) {
        pthread_mutex_lock(&l->shown[i].store->lock);
        l->shown[i].store->shown = NO_SLOT;
        pthread_mutex_unlock(&l->shown[i].store->lock);
        drop(t, swaps, &l->shown[i]);
    }
    if (swaps && swaps->count > 0) ASurfaceTransaction_setOnComplete(t, swaps, swapped);
    else free(swaps);
    ASurfaceTransaction_apply(t);
    ASurfaceTransaction_delete(t);
    ANativeWindow_release(l->window);
    free(l);
}

JNIEXPORT jint JNICALL FN(tableFile)(JNIEnv *env, jclass cls, jbyteArray jdata) {
    jsize n = (*env)->GetArrayLength(env, jdata);
    int fd = (int) syscall(__NR_memfd_create, "formats", 1u);
    if (fd < 0 || ftruncate(fd, n) != 0) {
        if (fd >= 0) close(fd);
        return -1;
    }
    jbyte *data = (*env)->GetByteArrayElements(env, jdata, NULL);
    ssize_t w = data ? write(fd, data, (size_t) n) : -1;
    if (data) (*env)->ReleaseByteArrayElements(env, jdata, data, JNI_ABORT);
    if (w == n) return fd;
    close(fd);
    return -1;
}
