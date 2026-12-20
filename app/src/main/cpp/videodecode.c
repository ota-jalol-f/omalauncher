#include <android/hardware_buffer.h>
#include <android/log.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <linux/dma-buf.h>
#include <media/NdkImageReader.h>
#include <media/NdkMediaCodec.h>
#include <media/NdkMediaFormat.h>
#include <poll.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <time.h>
#include <unistd.h>
#define VK_USE_PLATFORM_ANDROID_KHR
#include <vulkan/vulkan.h>
#include "nv12_shader.h"
#include "wire.h"

#define TAG "videodecode"
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define SURFACES 128
#define PICTURES 64
#define WAITING 256
#define WAIT_US 50000
#define IMAGE_WAIT_MS 500
#define COPY_WAIT_NS 1000000000ull
#define IMAGES_AT_ONCE 4
#define COLOR_NV12 21
#define COLOR_P010 54

static const char *const mimes[CODECS] = {"video/avc", "video/hevc", "video/x-vnd.on2.vp9", "video/av01", "video/x-vnd.on2.vp8"};
static char *names[CODECS];

static struct {
    VkPhysicalDevice phys;
    VkDevice dev;
    VkQueue queue;
    uint32_t family;
    VkPhysicalDeviceMemoryProperties mem;
    PFN_vkGetMemoryFdPropertiesKHR fdProps;
    PFN_vkGetAndroidHardwareBufferPropertiesANDROID ahbProps;
    int ready;
} gpu;
static pthread_once_t once = PTHREAD_ONCE_INIT;
static pthread_mutex_t queueLock = PTHREAD_MUTEX_INITIALIZER;

struct surface {
    struct wire_surface about;
    int fd;
    uint8_t *map;
    VkBuffer buffer;
    VkDeviceMemory memory;
};

struct picture {
    AHardwareBuffer *ahb;
    AHardwareBuffer_Desc desc;
    VkImage image;
    VkDeviceMemory memory;
    VkImageView view;
    VkDescriptorSet set;
};

struct pipe {
    VkBool32 deep;
    uint64_t format;
    VkSamplerYcbcrConversion conversion;
    VkSampler sampler;
    VkDescriptorSetLayout set_layout;
    VkPipelineLayout layout;
    VkPipeline pipeline;
    VkDescriptorPool pool;
};

struct session {
    int sock;
    struct wire_open open;
    AMediaCodec *codec;
    AImageReader *images;
    atomic_int stop;
    pthread_mutex_t lock, sending, arrival;
    pthread_cond_t arrived;
    int available;
    struct surface surfaces[SURFACES];
    struct { uint64_t seq; uint32_t surface; } waiting[WAITING];
    struct picture pictures[PICTURES];
    struct pipe pipe;
    VkCommandPool commands;
    VkCommandBuffer cmd;
    VkFence fence;
    int32_t stride, slice, crop_left, crop_top;
    uint64_t shown;
};

static int has(const VkExtensionProperties *list, uint32_t n, const char *name) {
    for (uint32_t i = 0; i < n; i++) if (!strcmp(list[i].extensionName, name)) return 1;
    return 0;
}

static void start_gpu(void) {
    VkApplicationInfo app = {.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO, .apiVersion = VK_API_VERSION_1_1};
    VkInstanceCreateInfo ici = {.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO, .pApplicationInfo = &app};
    VkInstance instance;
    if (vkCreateInstance(&ici, NULL, &instance) != VK_SUCCESS) return;
    uint32_t n = 1;
    if (vkEnumeratePhysicalDevices(instance, &n, &gpu.phys) < 0 || !n) return;
    static const char *const wanted[] = {
        "VK_KHR_external_memory_fd", "VK_EXT_external_memory_dma_buf", "VK_EXT_queue_family_foreign", "VK_ANDROID_external_memory_android_hardware_buffer",
    };
    uint32_t count = 0;
    vkEnumerateDeviceExtensionProperties(gpu.phys, NULL, &count, NULL);
    VkExtensionProperties *list = calloc(count, sizeof *list);
    if (!list) return;
    vkEnumerateDeviceExtensionProperties(gpu.phys, NULL, &count, list);
    int missing = 0;
    for (size_t i = 0; i < sizeof wanted / sizeof *wanted; i++) missing |= !has(list, count, wanted[i]);
    free(list);
    VkPhysicalDeviceSamplerYcbcrConversionFeatures ycbcr = {.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SAMPLER_YCBCR_CONVERSION_FEATURES};
    VkPhysicalDeviceFeatures2 features = {.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2, .pNext = &ycbcr};
    vkGetPhysicalDeviceFeatures2(gpu.phys, &features);
    if (missing || !ycbcr.samplerYcbcrConversion) return;
    VkQueueFamilyProperties families[16];
    uint32_t nf = 16;
    vkGetPhysicalDeviceQueueFamilyProperties(gpu.phys, &nf, families);
    gpu.family = UINT32_MAX;
    for (uint32_t i = 0; i < nf && gpu.family == UINT32_MAX; i++) if (families[i].queueFlags & VK_QUEUE_COMPUTE_BIT) gpu.family = i;
    if (gpu.family == UINT32_MAX) return;
    float priority = 1.0f;
    VkDeviceQueueCreateInfo qci = {.sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO, .queueFamilyIndex = gpu.family, .queueCount = 1, .pQueuePriorities = &priority};
    VkPhysicalDeviceSamplerYcbcrConversionFeatures on = {.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SAMPLER_YCBCR_CONVERSION_FEATURES, .samplerYcbcrConversion = VK_TRUE};
    VkDeviceCreateInfo dci = {
        .sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO, .pNext = &on, .queueCreateInfoCount = 1, .pQueueCreateInfos = &qci,
        .enabledExtensionCount = sizeof wanted / sizeof *wanted, .ppEnabledExtensionNames = wanted,
    };
    if (vkCreateDevice(gpu.phys, &dci, NULL, &gpu.dev) != VK_SUCCESS) return;
    vkGetDeviceQueue(gpu.dev, gpu.family, 0, &gpu.queue);
    vkGetPhysicalDeviceMemoryProperties(gpu.phys, &gpu.mem);
    gpu.fdProps = (PFN_vkGetMemoryFdPropertiesKHR) vkGetDeviceProcAddr(gpu.dev, "vkGetMemoryFdPropertiesKHR");
    gpu.ahbProps = (PFN_vkGetAndroidHardwareBufferPropertiesANDROID) vkGetDeviceProcAddr(gpu.dev, "vkGetAndroidHardwareBufferPropertiesANDROID");
    gpu.ready = gpu.fdProps && gpu.ahbProps;
}

static int memory_type(uint32_t bits) {
    for (uint32_t i = 0; i < gpu.mem.memoryTypeCount; i++) if (bits & 1u << i) return (int) i;
    return -1;
}

static int read_all(int sock, void *into, size_t n, int *fd) {
    char *at = into;
    while (n) {
        char room[CMSG_SPACE(sizeof(int))];
        struct iovec part = {at, n};
        struct msghdr m = {.msg_iov = &part, .msg_iovlen = 1, .msg_control = room, .msg_controllen = sizeof room};
        ssize_t got = recvmsg(sock, &m, MSG_CMSG_CLOEXEC);
        if (got < 0 && errno == EINTR) continue;
        if (got <= 0) return 0;
        struct cmsghdr *c = CMSG_FIRSTHDR(&m);
        if (c && c->cmsg_type == SCM_RIGHTS) {
            int arrived;
            memcpy(&arrived, CMSG_DATA(c), sizeof arrived);
            if (fd && *fd < 0) *fd = arrived;
            else close(arrived);
        }
        at += got;
        n -= (size_t) got;
    }
    return 1;
}

static int skip(int sock, size_t n) {
    char room[4096];
    while (n) {
        size_t part = n < sizeof room ? n : sizeof room;
        if (!read_all(sock, room, part, NULL)) return 0;
        n -= part;
    }
    return 1;
}

static void answer(struct session *s, uint64_t seq, uint32_t surface, int ok) {
    struct { struct wire_head head; struct wire_done done; } m = {{WIRE_DONE, sizeof m.done}, {seq, surface, (uint32_t) ok}};
    pthread_mutex_lock(&s->sending);
    if (send(s->sock, &m, sizeof m, MSG_NOSIGNAL) != (ssize_t) sizeof m) atomic_store(&s->stop, 1);
    pthread_mutex_unlock(&s->sending);
}

static void surface_free(struct surface *f) {
    if (f->buffer) vkDestroyBuffer(gpu.dev, f->buffer, NULL);
    if (f->memory) vkFreeMemory(gpu.dev, f->memory, NULL);
    if (f->map) munmap(f->map, f->about.size);
    if (f->about.size) close(f->fd);
    *f = (struct surface) {0};
}

static int surface_take(struct session *s, const struct wire_surface *about, int fd) {
    off_t size = lseek(fd, 0, SEEK_END);
    uint64_t chroma = (uint64_t) about->stride * ((about->height + 1) / 2);
    if (about->stride % 4 || about->uv_offset % 4 || !about->size || size < (off_t) about->size || about->uv_offset + chroma > about->size || (uint64_t) about->stride * about->height > about->uv_offset) {
        LOGW("a surface %ux%u doesn't fit its %lld bytes", about->width, about->height, (long long) size);
        close(fd);
        return 0;
    }
    struct surface f = {.about = *about, .fd = fd};
    if (s->images) {
        VkExternalMemoryBufferCreateInfo external = {.sType = VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_BUFFER_CREATE_INFO, .handleTypes = VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT};
        VkBufferCreateInfo bci = {.sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO, .pNext = &external, .size = (VkDeviceSize) size, .usage = VK_BUFFER_USAGE_STORAGE_BUFFER_BIT};
        VkMemoryFdPropertiesKHR props = {.sType = VK_STRUCTURE_TYPE_MEMORY_FD_PROPERTIES_KHR};
        VkResult r = vkCreateBuffer(gpu.dev, &bci, NULL, &f.buffer);
        if (r == VK_SUCCESS) r = gpu.fdProps(gpu.dev, VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT, fd, &props);
        if (r == VK_SUCCESS) {
            VkMemoryRequirements need;
            vkGetBufferMemoryRequirements(gpu.dev, f.buffer, &need);
            int type = memory_type(props.memoryTypeBits & need.memoryTypeBits), own = fcntl(fd, F_DUPFD_CLOEXEC, 0);
            VkImportMemoryFdInfoKHR from = {.sType = VK_STRUCTURE_TYPE_IMPORT_MEMORY_FD_INFO_KHR, .handleType = VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT, .fd = own};
            VkMemoryAllocateInfo mai = {.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO, .pNext = &from, .allocationSize = (VkDeviceSize) size, .memoryTypeIndex = (uint32_t) type};
            r = type < 0 ? VK_ERROR_FEATURE_NOT_PRESENT : vkAllocateMemory(gpu.dev, &mai, NULL, &f.memory);
            if (r != VK_SUCCESS) close(own);
        }
        if (r == VK_SUCCESS) r = vkBindBufferMemory(gpu.dev, f.buffer, f.memory, 0);
        if (r != VK_SUCCESS) {
            LOGW("can't import a surface: %d", r);
            surface_free(&f);
            return 0;
        }
    } else {
        f.map = mmap(NULL, about->size, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
        if (f.map == MAP_FAILED) {
            f.map = NULL;
            surface_free(&f);
            return 0;
        }
    }
    pthread_mutex_lock(&s->lock);
    struct surface *to = NULL;
    for (int i = 0; i < SURFACES && !to; i++) if (s->surfaces[i].about.size && s->surfaces[i].about.id == about->id) to = &s->surfaces[i];
    for (int i = 0; i < SURFACES && !to; i++) if (!s->surfaces[i].about.size) to = &s->surfaces[i];
    if (to) {
        surface_free(to);
        *to = f;
    }
    pthread_mutex_unlock(&s->lock);
    if (!to) surface_free(&f);
    return to != NULL;
}

static struct surface *surface_by(struct session *s, uint32_t id) {
    for (int i = 0; i < SURFACES; i++) if (s->surfaces[i].about.size && s->surfaces[i].about.id == id) return &s->surfaces[i];
    return NULL;
}

static int pipe_for(struct session *s, const VkAndroidHardwareBufferFormatPropertiesANDROID *f, VkBool32 deep) {
    struct pipe *p = &s->pipe;
    if (p->pipeline) return p->format == f->externalFormat && p->deep == deep;
    p->deep = deep;
    p->format = f->externalFormat;
    VkExternalFormatANDROID external = {.sType = VK_STRUCTURE_TYPE_EXTERNAL_FORMAT_ANDROID, .externalFormat = f->externalFormat};
    VkSamplerYcbcrConversionCreateInfo cci = {
        .sType = VK_STRUCTURE_TYPE_SAMPLER_YCBCR_CONVERSION_CREATE_INFO, .pNext = &external, .ycbcrModel = VK_SAMPLER_YCBCR_MODEL_CONVERSION_RGB_IDENTITY, .ycbcrRange = VK_SAMPLER_YCBCR_RANGE_ITU_FULL,
        .xChromaOffset = f->suggestedXChromaOffset, .yChromaOffset = f->suggestedYChromaOffset, .chromaFilter = VK_FILTER_NEAREST,
    };
    if (vkCreateSamplerYcbcrConversion(gpu.dev, &cci, NULL, &p->conversion) != VK_SUCCESS) return 0;
    VkSamplerYcbcrConversionInfo with = {.sType = VK_STRUCTURE_TYPE_SAMPLER_YCBCR_CONVERSION_INFO, .conversion = p->conversion};
    VkSamplerCreateInfo sci = {
        .sType = VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO, .pNext = &with, .addressModeU = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE, .addressModeV = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE,
        .addressModeW = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE,
    };
    if (vkCreateSampler(gpu.dev, &sci, NULL, &p->sampler) != VK_SUCCESS) return 0;
    VkDescriptorSetLayoutBinding binds[] = {
        {.binding = 0, .descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, .descriptorCount = 1, .stageFlags = VK_SHADER_STAGE_COMPUTE_BIT, .pImmutableSamplers = &p->sampler},
        {.binding = 1, .descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, .descriptorCount = 1, .stageFlags = VK_SHADER_STAGE_COMPUTE_BIT},
    };
    VkDescriptorSetLayoutCreateInfo lci = {.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO, .bindingCount = 2, .pBindings = binds};
    VkPushConstantRange push = {.stageFlags = VK_SHADER_STAGE_COMPUTE_BIT, .size = 32};
    VkPipelineLayoutCreateInfo pli = {.sType = VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO, .setLayoutCount = 1, .pSetLayouts = &p->set_layout, .pushConstantRangeCount = 1, .pPushConstantRanges = &push};
    VkDescriptorPoolSize sizes[] = {{VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, PICTURES * 4}, {VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, PICTURES}};
    VkDescriptorPoolCreateInfo dpi = {.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO, .flags = VK_DESCRIPTOR_POOL_CREATE_FREE_DESCRIPTOR_SET_BIT, .maxSets = PICTURES, .poolSizeCount = 2, .pPoolSizes = sizes};
    if (vkCreateDescriptorSetLayout(gpu.dev, &lci, NULL, &p->set_layout) != VK_SUCCESS || vkCreatePipelineLayout(gpu.dev, &pli, NULL, &p->layout) != VK_SUCCESS || vkCreateDescriptorPool(gpu.dev, &dpi, NULL, &p->pool) != VK_SUCCESS) return 0;
    VkShaderModuleCreateInfo smi = {.sType = VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO, .codeSize = sizeof nv12_shader, .pCode = nv12_shader};
    VkShaderModule module;
    if (vkCreateShaderModule(gpu.dev, &smi, NULL, &module) != VK_SUCCESS) return 0;
    VkSpecializationMapEntry entry = {.size = sizeof deep};
    VkSpecializationInfo special = {.mapEntryCount = 1, .pMapEntries = &entry, .dataSize = sizeof deep, .pData = &deep};
    VkComputePipelineCreateInfo pci = {
        .sType = VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO, .layout = p->layout,
        .stage = {.sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO, .stage = VK_SHADER_STAGE_COMPUTE_BIT, .module = module, .pName = "main", .pSpecializationInfo = &special},
    };
    VkResult r = vkCreateComputePipelines(gpu.dev, VK_NULL_HANDLE, 1, &pci, NULL, &p->pipeline);
    vkDestroyShaderModule(gpu.dev, module, NULL);
    return r == VK_SUCCESS;
}

static void picture_free(struct session *s, struct picture *p) {
    if (p->set) vkFreeDescriptorSets(gpu.dev, s->pipe.pool, 1, &p->set);
    if (p->view) vkDestroyImageView(gpu.dev, p->view, NULL);
    if (p->image) vkDestroyImage(gpu.dev, p->image, NULL);
    if (p->memory) vkFreeMemory(gpu.dev, p->memory, NULL);
    if (p->ahb) AHardwareBuffer_release(p->ahb);
    *p = (struct picture) {0};
}

static struct picture *picture_of(struct session *s, AHardwareBuffer *ahb, VkBool32 deep) {
    struct picture *p = NULL;
    for (int i = 0; i < PICTURES; i++) if (s->pictures[i].ahb == ahb) return &s->pictures[i];
    for (int i = 0; i < PICTURES && !p; i++) if (!s->pictures[i].ahb) p = &s->pictures[i];
    if (!p) {
        for (int i = 0; i < PICTURES; i++) picture_free(s, &s->pictures[i]);
        p = &s->pictures[0];
    }
    AHardwareBuffer_acquire(ahb);
    p->ahb = ahb;
    AHardwareBuffer_describe(ahb, &p->desc);
    VkAndroidHardwareBufferFormatPropertiesANDROID format = {.sType = VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_FORMAT_PROPERTIES_ANDROID};
    VkAndroidHardwareBufferPropertiesANDROID props = {.sType = VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_PROPERTIES_ANDROID, .pNext = &format};
    VkResult r = gpu.ahbProps(gpu.dev, ahb, &props);
    if (r == VK_SUCCESS && !pipe_for(s, &format, deep)) r = VK_ERROR_FORMAT_NOT_SUPPORTED;
    if (r == VK_SUCCESS) {
        VkExternalFormatANDROID external = {.sType = VK_STRUCTURE_TYPE_EXTERNAL_FORMAT_ANDROID, .externalFormat = format.externalFormat};
        VkExternalMemoryImageCreateInfo from = {.sType = VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_IMAGE_CREATE_INFO, .pNext = &external, .handleTypes = VK_EXTERNAL_MEMORY_HANDLE_TYPE_ANDROID_HARDWARE_BUFFER_BIT_ANDROID};
        VkImageCreateInfo ici = {
            .sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO, .pNext = &from, .imageType = VK_IMAGE_TYPE_2D, .extent = {p->desc.width, p->desc.height, 1}, .mipLevels = 1, .arrayLayers = 1,
            .samples = VK_SAMPLE_COUNT_1_BIT, .usage = VK_IMAGE_USAGE_SAMPLED_BIT,
        };
        r = vkCreateImage(gpu.dev, &ici, NULL, &p->image);
    }
    if (r == VK_SUCCESS) {
        VkImportAndroidHardwareBufferInfoANDROID import = {.sType = VK_STRUCTURE_TYPE_IMPORT_ANDROID_HARDWARE_BUFFER_INFO_ANDROID, .buffer = ahb};
        VkMemoryDedicatedAllocateInfo own = {.sType = VK_STRUCTURE_TYPE_MEMORY_DEDICATED_ALLOCATE_INFO, .pNext = &import, .image = p->image};
        VkMemoryAllocateInfo mai = {.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO, .pNext = &own, .allocationSize = props.allocationSize, .memoryTypeIndex = (uint32_t) memory_type(props.memoryTypeBits)};
        r = vkAllocateMemory(gpu.dev, &mai, NULL, &p->memory);
    }
    if (r == VK_SUCCESS) r = vkBindImageMemory(gpu.dev, p->image, p->memory, 0);
    if (r == VK_SUCCESS) {
        VkSamplerYcbcrConversionInfo with = {.sType = VK_STRUCTURE_TYPE_SAMPLER_YCBCR_CONVERSION_INFO, .conversion = s->pipe.conversion};
        VkImageViewCreateInfo vci = {.sType = VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO, .pNext = &with, .image = p->image, .viewType = VK_IMAGE_VIEW_TYPE_2D, .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1}};
        r = vkCreateImageView(gpu.dev, &vci, NULL, &p->view);
    }
    if (r == VK_SUCCESS) {
        VkDescriptorSetAllocateInfo dai = {.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO, .descriptorPool = s->pipe.pool, .descriptorSetCount = 1, .pSetLayouts = &s->pipe.set_layout};
        r = vkAllocateDescriptorSets(gpu.dev, &dai, &p->set);
    }
    if (r == VK_SUCCESS) return p;
    LOGW("can't read a decoded picture %ux%u: %d", p->desc.width, p->desc.height, r);
    picture_free(s, p);
    return NULL;
}

static int copy_on_gpu(struct session *s, AImage *image, struct surface *to) {
    AHardwareBuffer *ahb;
    AImageCropRect crop = {0};
    if (AImage_getHardwareBuffer(image, &ahb) != AMEDIA_OK) return 0;
    AImage_getCropRect(image, &crop);
    VkBool32 deep = to->about.format == FORMAT_P010;
    struct picture *p = picture_of(s, ahb, deep);
    if (!p) return 0;
    VkDescriptorImageInfo in = {.imageView = p->view, .imageLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
    VkDescriptorBufferInfo out = {.buffer = to->buffer, .range = VK_WHOLE_SIZE};
    VkWriteDescriptorSet writes[] = {
        {.sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, .dstSet = p->set, .dstBinding = 0, .descriptorCount = 1, .descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, .pImageInfo = &in},
        {.sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, .dstSet = p->set, .dstBinding = 1, .descriptorCount = 1, .descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, .pBufferInfo = &out},
    };
    vkUpdateDescriptorSets(gpu.dev, 2, writes, 0, NULL);
    struct {
        float scale[2];
        int32_t from[2], size[2];
        uint32_t stride, chroma;
    } place = {
        {1.0f / (float) p->desc.width, 1.0f / (float) p->desc.height}, {crop.left, crop.top}, {(int32_t) to->about.width, (int32_t) to->about.height}, to->about.stride / 4, to->about.uv_offset / 4,
    };
    VkCommandBufferBeginInfo begin = {.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO, .flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT};
    vkBeginCommandBuffer(s->cmd, &begin);
    VkImageMemoryBarrier take = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER, .dstAccessMask = VK_ACCESS_SHADER_READ_BIT, .oldLayout = VK_IMAGE_LAYOUT_UNDEFINED, .newLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
        .srcQueueFamilyIndex = VK_QUEUE_FAMILY_FOREIGN_EXT, .dstQueueFamilyIndex = gpu.family, .image = p->image, .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1},
    };
    vkCmdPipelineBarrier(s->cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, 0, NULL, 0, NULL, 1, &take);
    vkCmdBindPipeline(s->cmd, VK_PIPELINE_BIND_POINT_COMPUTE, s->pipe.pipeline);
    vkCmdBindDescriptorSets(s->cmd, VK_PIPELINE_BIND_POINT_COMPUTE, s->pipe.layout, 0, 1, &p->set, 0, NULL);
    vkCmdPushConstants(s->cmd, s->pipe.layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof place, &place);
    uint32_t across = deep ? 32 : 64;
    vkCmdDispatch(s->cmd, (to->about.width + across - 1) / across, (to->about.height + 15) / 16, 1);
    VkBufferMemoryBarrier give = {
        .sType = VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER, .srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT, .srcQueueFamilyIndex = gpu.family, .dstQueueFamilyIndex = VK_QUEUE_FAMILY_FOREIGN_EXT, .buffer = to->buffer, .size = VK_WHOLE_SIZE,
    };
    vkCmdPipelineBarrier(s->cmd, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, 0, 0, NULL, 1, &give, 0, NULL);
    vkEndCommandBuffer(s->cmd);
    VkSubmitInfo submit = {.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO, .commandBufferCount = 1, .pCommandBuffers = &s->cmd};
    vkResetFences(gpu.dev, 1, &s->fence);
    pthread_mutex_lock(&queueLock);
    VkResult r = vkQueueSubmit(gpu.queue, 1, &submit, s->fence);
    pthread_mutex_unlock(&queueLock);
    if (r == VK_SUCCESS) r = vkWaitForFences(gpu.dev, 1, &s->fence, VK_TRUE, COPY_WAIT_NS);
    if (r != VK_SUCCESS) LOGW("copying a picture: %d", r);
    return r == VK_SUCCESS;
}

static void copy_on_cpu(struct session *s, const uint8_t *from, size_t size, struct surface *to) {
    size_t row = (size_t) to->about.width * (to->about.format == FORMAT_P010 ? 2 : 1), stride = (size_t) s->stride, chroma = stride * (size_t) s->slice;
    struct dma_buf_sync sync = {.flags = DMA_BUF_SYNC_START | DMA_BUF_SYNC_WRITE};
    ioctl(to->fd, DMA_BUF_IOCTL_SYNC, &sync);
    for (uint32_t y = 0; y < to->about.height && y * stride + row <= size; y++) memcpy(to->map + (size_t) y * to->about.stride, from + y * stride, row);
    for (uint32_t y = 0; y < (to->about.height + 1) / 2 && chroma + y * stride + row <= size; y++) memcpy(to->map + to->about.uv_offset + (size_t) y * to->about.stride, from + chroma + y * stride, row);
    sync.flags = DMA_BUF_SYNC_END | DMA_BUF_SYNC_WRITE;
    ioctl(to->fd, DMA_BUF_IOCTL_SYNC, &sync);
}

static void image_arrived(void *context, AImageReader *reader) {
    struct session *s = context;
    pthread_mutex_lock(&s->arrival);
    s->available++;
    pthread_cond_signal(&s->arrived);
    pthread_mutex_unlock(&s->arrival);
}

static AImage *next_image(struct session *s) {
    struct timespec until;
    clock_gettime(CLOCK_REALTIME, &until);
    until.tv_nsec += IMAGE_WAIT_MS * 1000000l;
    until.tv_sec += until.tv_nsec / 1000000000;
    until.tv_nsec %= 1000000000;
    pthread_mutex_lock(&s->arrival);
    int r = 0;
    while (!s->available && r == 0) r = pthread_cond_timedwait(&s->arrived, &s->arrival, &until);
    int have = s->available > 0;
    if (have) s->available--;
    pthread_mutex_unlock(&s->arrival);
    AImage *image = NULL;
    if (have) AImageReader_acquireNextImage(s->images, &image);
    return image;
}

static uint32_t waited_for(struct session *s, uint64_t seq) {
    pthread_mutex_lock(&s->lock);
    uint32_t surface = 0;
    if (s->waiting[seq % WAITING].seq == seq) {
        surface = s->waiting[seq % WAITING].surface;
        s->waiting[seq % WAITING].seq = 0;
    }
    pthread_mutex_unlock(&s->lock);
    return surface;
}

static void give_up_before(struct session *s, uint64_t seq) {
    for (int i = 0; i < WAITING; i++) {
        uint64_t old = s->waiting[i].seq;
        if (!old || old >= seq) continue;
        uint32_t surface = waited_for(s, old);
        if (surface) answer(s, old, surface, 0);
    }
}

static void deliver(struct session *s, size_t index, const AMediaCodecBufferInfo *info) {
    uint64_t seq = (uint64_t) info->presentationTimeUs;
    uint32_t id = waited_for(s, seq);
    int ok = 0;
    if (s->images) {
        AImage *image = NULL;
        if (AMediaCodec_releaseOutputBufferAtTime(s->codec, index, (int64_t) seq * 1000) == AMEDIA_OK) image = next_image(s);
        if (image) {
            pthread_mutex_lock(&s->lock);
            struct surface *to = surface_by(s, id);
            if (to) ok = copy_on_gpu(s, image, to);
            pthread_mutex_unlock(&s->lock);
            AImage_delete(image);
        }
    } else {
        size_t size = 0;
        const uint8_t *from = AMediaCodec_getOutputBuffer(s->codec, index, &size);
        pthread_mutex_lock(&s->lock);
        struct surface *to = surface_by(s, id);
        if (to && from && s->stride) {
            copy_on_cpu(s, from + info->offset, (size_t) info->size, to);
            ok = 1;
        }
        pthread_mutex_unlock(&s->lock);
        AMediaCodec_releaseOutputBuffer(s->codec, index, false);
    }
    s->shown++;
    if (id) answer(s, seq, id, ok);
    if (s->open.codec == CODEC_VP9 || s->open.codec == CODEC_AV1 || s->open.codec == CODEC_VP8) give_up_before(s, seq);
}

static void learn_format(struct session *s) {
    AMediaFormat *f = AMediaCodec_getOutputFormat(s->codec);
    if (!f) return;
    int32_t width = (int32_t) s->open.width, height = (int32_t) s->open.height, color = 0;
    AMediaFormat_getInt32(f, AMEDIAFORMAT_KEY_WIDTH, &width);
    AMediaFormat_getInt32(f, AMEDIAFORMAT_KEY_HEIGHT, &height);
    AMediaFormat_getInt32(f, AMEDIAFORMAT_KEY_COLOR_FORMAT, &color);
    s->stride = width;
    s->slice = height;
    AMediaFormat_getInt32(f, AMEDIAFORMAT_KEY_STRIDE, &s->stride);
    AMediaFormat_getInt32(f, AMEDIAFORMAT_KEY_SLICE_HEIGHT, &s->slice);
    if (!s->images && color != COLOR_NV12 && color != COLOR_P010) {
        LOGW("pictures in color format %d can't be used", color);
        s->stride = 0;
    }
    LOGI("pictures %dx%d stride %d rows %d format %d", width, height, s->stride, s->slice, color);
    AMediaFormat_delete(f);
}

static void *drain(void *arg) {
    struct session *s = arg;
    while (!atomic_load(&s->stop)) {
        AMediaCodecBufferInfo info;
        ssize_t index = AMediaCodec_dequeueOutputBuffer(s->codec, &info, WAIT_US);
        if (index >= 0) {
            deliver(s, (size_t) index, &info);
        } else if (index == AMEDIACODEC_INFO_OUTPUT_FORMAT_CHANGED) {
            learn_format(s);
        } else if (index != AMEDIACODEC_INFO_TRY_AGAIN_LATER && index != AMEDIACODEC_INFO_OUTPUT_BUFFERS_CHANGED) {
            LOGW("decoder: %zd", index);
            atomic_store(&s->stop, 1);
            shutdown(s->sock, SHUT_RDWR);
        }
    }
    return NULL;
}

static int open_gpu(struct session *s) {
    pthread_once(&once, start_gpu);
    if (!gpu.ready) return 0;
    VkCommandPoolCreateInfo pci = {.sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO, .flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT, .queueFamilyIndex = gpu.family};
    VkFenceCreateInfo fci = {.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
    if (vkCreateCommandPool(gpu.dev, &pci, NULL, &s->commands) != VK_SUCCESS || vkCreateFence(gpu.dev, &fci, NULL, &s->fence) != VK_SUCCESS) return 0;
    VkCommandBufferAllocateInfo cai = {.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO, .commandPool = s->commands, .level = VK_COMMAND_BUFFER_LEVEL_PRIMARY, .commandBufferCount = 1};
    return vkAllocateCommandBuffers(gpu.dev, &cai, &s->cmd) == VK_SUCCESS;
}

static int open_decoder(struct session *s) {
    const struct wire_open *o = &s->open;
    if (o->codec >= CODECS || !names[o->codec] || o->width < 16 || o->height < 16 || o->width > 8192 || o->height > 8192) return 0;
    s->codec = AMediaCodec_createCodecByName(names[o->codec]);
    if (!s->codec) return 0;
    ANativeWindow *window = NULL;
    if (open_gpu(s) && AImageReader_newWithUsage((int32_t) o->width, (int32_t) o->height, AIMAGE_FORMAT_PRIVATE, AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE, IMAGES_AT_ONCE, &s->images) == AMEDIA_OK) {
        AImageReader_ImageListener listener = {s, image_arrived};
        AImageReader_setImageListener(s->images, &listener);
        AImageReader_getWindow(s->images, &window);
    }
    AMediaFormat *f = AMediaFormat_new();
    AMediaFormat_setString(f, AMEDIAFORMAT_KEY_MIME, mimes[o->codec]);
    AMediaFormat_setInt32(f, AMEDIAFORMAT_KEY_WIDTH, (int32_t) o->width);
    AMediaFormat_setInt32(f, AMEDIAFORMAT_KEY_HEIGHT, (int32_t) o->height);
    AMediaFormat_setInt32(f, AMEDIAFORMAT_KEY_MAX_INPUT_SIZE, (int32_t) (o->width * o->height < 1u << 20 ? 1u << 20 : o->width * o->height));
    AMediaFormat_setInt32(f, "low-latency", 1);
    AMediaFormat_setInt32(f, "priority", 0);
    AMediaFormat_setInt32(f, "allow-frame-drop", 0);
    AMediaFormat_setInt32(f, "vendor.qti-ext-dec-low-latency.enable", 1);
    AMediaFormat_setInt32(f, "vendor.qti-ext-dec-picture-order.enable", 1);
    if (!window) AMediaFormat_setInt32(f, AMEDIAFORMAT_KEY_COLOR_FORMAT, o->ten_bit ? COLOR_P010 : COLOR_NV12);
    media_status_t r = AMediaCodec_configure(s->codec, f, window, NULL, 0);
    if (r == AMEDIA_OK) r = AMediaCodec_start(s->codec);
    LOGI("%s %ux%u%s: %s, %d", names[o->codec], o->width, o->height, o->ten_bit ? " 10 bit" : "", window ? "pictures go by GPU" : "pictures go by CPU", r);
    AMediaFormat_delete(f);
    return r == AMEDIA_OK;
}

static int feed(struct session *s, size_t size) {
    struct wire_decode order;
    if (size < sizeof order || !read_all(s->sock, &order, sizeof order, NULL)) return 0;
    size -= sizeof order;
    ssize_t index = -1;
    while (index < 0 && !atomic_load(&s->stop)) {
        index = AMediaCodec_dequeueInputBuffer(s->codec, WAIT_US);
        if (index < 0 && index != AMEDIACODEC_INFO_TRY_AGAIN_LATER) return 0;
    }
    if (index < 0) return 0;
    size_t room = 0;
    uint8_t *to = AMediaCodec_getInputBuffer(s->codec, (size_t) index, &room);
    if (!to || size > room) {
        LOGW("a unit of %zu bytes doesn't fit %zu", size, room);
        return 0;
    }
    if (!read_all(s->sock, to, size, NULL)) return 0;
    if (!(order.flags & DECODE_SILENT)) {
        pthread_mutex_lock(&s->lock);
        s->waiting[order.seq % WAITING].seq = order.seq;
        s->waiting[order.seq % WAITING].surface = order.surface;
        pthread_mutex_unlock(&s->lock);
    }
    if (AMediaCodec_queueInputBuffer(s->codec, (size_t) index, 0, size, order.seq, 0) != AMEDIA_OK) return 0;
    if (order.flags & DECODE_SILENT) answer(s, order.seq, order.surface, 1);
    return 1;
}

static void close_session(struct session *s) {
    if (s->codec) {
        AMediaCodec_stop(s->codec);
        AMediaCodec_delete(s->codec);
    }
    if (s->images) AImageReader_setImageListener(s->images, NULL);
    for (int i = 0; i < PICTURES; i++) picture_free(s, &s->pictures[i]);
    if (s->images) AImageReader_delete(s->images);
    for (int i = 0; i < SURFACES; i++) surface_free(&s->surfaces[i]);
    if (gpu.ready) {
        struct pipe *p = &s->pipe;
        if (p->pipeline) vkDestroyPipeline(gpu.dev, p->pipeline, NULL);
        if (p->pool) vkDestroyDescriptorPool(gpu.dev, p->pool, NULL);
        if (p->layout) vkDestroyPipelineLayout(gpu.dev, p->layout, NULL);
        if (p->set_layout) vkDestroyDescriptorSetLayout(gpu.dev, p->set_layout, NULL);
        if (p->sampler) vkDestroySampler(gpu.dev, p->sampler, NULL);
        if (p->conversion) vkDestroySamplerYcbcrConversion(gpu.dev, p->conversion, NULL);
        if (s->fence) vkDestroyFence(gpu.dev, s->fence, NULL);
        if (s->commands) vkDestroyCommandPool(gpu.dev, s->commands, NULL);
    }
    close(s->sock);
    pthread_mutex_destroy(&s->lock);
    pthread_mutex_destroy(&s->sending);
    pthread_mutex_destroy(&s->arrival);
    pthread_cond_destroy(&s->arrived);
    free(s);
}

static void *serve(void *arg) {
    struct session *s = calloc(1, sizeof *s);
    if (!s) {
        close((int) (intptr_t) arg);
        return NULL;
    }
    s->sock = (int) (intptr_t) arg;
    pthread_mutex_init(&s->lock, NULL);
    pthread_mutex_init(&s->sending, NULL);
    pthread_mutex_init(&s->arrival, NULL);
    pthread_cond_init(&s->arrived, NULL);
    struct wire_head head;
    struct { struct wire_head head; struct wire_opened opened; } hello = {{WIRE_OPEN, sizeof hello.opened}, {0}};
    if (!read_all(s->sock, &head, sizeof head, NULL) || head.type != WIRE_OPEN || head.size != sizeof s->open || !read_all(s->sock, &s->open, sizeof s->open, NULL) || s->open.version != WIRE_VERSION) {
        close_session(s);
        return NULL;
    }
    for (int i = 0; i < CODECS; i++) if (names[i]) hello.opened.codecs |= 1u << i;
    int decoding = s->open.codec < CODECS;
    hello.opened.ok = !decoding || open_decoder(s);
    pthread_t out;
    if (send(s->sock, &hello, sizeof hello, MSG_NOSIGNAL) != (ssize_t) sizeof hello || !decoding || !hello.opened.ok || pthread_create(&out, NULL, drain, s) != 0) {
        close_session(s);
        return NULL;
    }
    int fd = -1, ok = 1;
    while (ok && !atomic_load(&s->stop) && read_all(s->sock, &head, sizeof head, &fd)) {
        struct wire_surface about;
        uint32_t id;
        if (head.type == WIRE_SURFACE && head.size == sizeof about && fd >= 0) {
            ok = read_all(s->sock, &about, sizeof about, NULL) && surface_take(s, &about, fd);
            fd = -1;
        } else if (head.type == WIRE_FORGET && head.size == sizeof id) {
            ok = read_all(s->sock, &id, sizeof id, NULL);
            pthread_mutex_lock(&s->lock);
            struct surface *gone = surface_by(s, id);
            if (gone) surface_free(gone);
            pthread_mutex_unlock(&s->lock);
        } else if (head.type == WIRE_DECODE) {
            ok = feed(s, head.size);
        } else {
            ok = skip(s->sock, head.size);
        }
    }
    if (fd >= 0) close(fd);
    atomic_store(&s->stop, 1);
    shutdown(s->sock, SHUT_RDWR);
    pthread_join(out, NULL);
    LOGI("closed after %llu pictures", (unsigned long long) s->shown);
    close_session(s);
    return NULL;
}

static void *listen_on(void *arg) {
    int sock = (int) (intptr_t) arg;
    for (;;) {
        int c = accept4(sock, NULL, NULL, SOCK_CLOEXEC);
        if (c < 0) {
            if (errno == EINTR || errno == ECONNABORTED) continue;
            LOGW("accept: %s", strerror(errno));
            close(sock);
            return NULL;
        }
        pthread_t t;
        if (pthread_create(&t, NULL, serve, (void *) (intptr_t) c) == 0) pthread_detach(t);
        else close(c);
    }
}

JNIEXPORT jboolean JNICALL Java_dev_omalauncher_linux_VideoDecoder_listen(JNIEnv *env, jclass cls, jstring path, jobjectArray decoders) {
    for (int i = 0; i < CODECS; i++) {
        jstring name = (*env)->GetObjectArrayElement(env, decoders, i);
        if (!name) continue;
        const char *text = (*env)->GetStringUTFChars(env, name, NULL);
        names[i] = text ? strdup(text) : NULL;
        if (text) (*env)->ReleaseStringUTFChars(env, name, text);
    }
    struct sockaddr_un at = {.sun_family = AF_UNIX};
    jsize n = (*env)->GetStringUTFLength(env, path);
    if ((size_t) n >= sizeof at.sun_path) return JNI_FALSE;
    (*env)->GetStringUTFRegion(env, path, 0, (*env)->GetStringLength(env, path), at.sun_path);
    unlink(at.sun_path);
    int sock = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    pthread_t t;
    if (sock < 0 || bind(sock, (struct sockaddr *) &at, sizeof at) != 0 || listen(sock, 16) != 0 || pthread_create(&t, NULL, listen_on, (void *) (intptr_t) sock) != 0) {
        LOGW("no video socket: %s", strerror(errno));
        if (sock >= 0) close(sock);
        return JNI_FALSE;
    }
    pthread_detach(t);
    return JNI_TRUE;
}
