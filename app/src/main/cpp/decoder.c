#include <android/hardware_buffer.h>
#include <android/log.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/dma-buf.h>
#include <media/NdkImageReader.h>
#include <media/NdkMediaCodec.h>
#include <media/NdkMediaFormat.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <time.h>
#include <unistd.h>
#define VK_USE_PLATFORM_ANDROID_KHR
#include <vulkan/vulkan.h>
#include "decoder.h"
#include "nv12_shader.h"

#define TAG "videodecode"
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define PICTURES 64
#define WAIT_US 50000
#define IMAGE_WAIT_MS 500
#define COPY_WAIT_NS 1000000000ull
#define IMAGES_AT_ONCE 4
#define COLOR_NV12 21
#define COLOR_P010 54
#define QCOM_TP10_COMPRESSED 0x7fa30c09
#define QCOM_P010 0x7fa30c0a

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

struct decoder {
    int codec, flags;
    uint32_t width, height;
    AMediaCodec *media;
    AImageReader *images;
    pthread_mutex_t arrival;
    pthread_cond_t arrived;
    int available;
    struct picture pictures[PICTURES];
    struct pipe pipe;
    VkCommandPool commands;
    VkCommandBuffer cmd;
    VkFence fence;
    int32_t stride, slice;
    struct shape shape;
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

static int pipe_for(struct decoder *d, const VkAndroidHardwareBufferFormatPropertiesANDROID *f, VkBool32 deep) {
    struct pipe *p = &d->pipe;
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

static void picture_free(struct decoder *d, struct picture *p) {
    if (p->set) vkFreeDescriptorSets(gpu.dev, d->pipe.pool, 1, &p->set);
    if (p->view) vkDestroyImageView(gpu.dev, p->view, NULL);
    if (p->image) vkDestroyImage(gpu.dev, p->image, NULL);
    if (p->memory) vkFreeMemory(gpu.dev, p->memory, NULL);
    if (p->ahb) AHardwareBuffer_release(p->ahb);
    *p = (struct picture) {0};
}

static struct picture *picture_of(struct decoder *d, AHardwareBuffer *ahb, VkBool32 deep) {
    struct picture *p = NULL;
    for (int i = 0; i < PICTURES; i++) if (d->pictures[i].ahb == ahb) return &d->pictures[i];
    for (int i = 0; i < PICTURES && !p; i++) if (!d->pictures[i].ahb) p = &d->pictures[i];
    if (!p) {
        for (int i = 0; i < PICTURES; i++) picture_free(d, &d->pictures[i]);
        p = &d->pictures[0];
    }
    AHardwareBuffer_acquire(ahb);
    p->ahb = ahb;
    AHardwareBuffer_describe(ahb, &p->desc);
    VkAndroidHardwareBufferFormatPropertiesANDROID format = {.sType = VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_FORMAT_PROPERTIES_ANDROID};
    VkAndroidHardwareBufferPropertiesANDROID props = {.sType = VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_PROPERTIES_ANDROID, .pNext = &format};
    VkResult r = gpu.ahbProps(gpu.dev, ahb, &props);
    if (r == VK_SUCCESS && !pipe_for(d, &format, deep)) r = VK_ERROR_FORMAT_NOT_SUPPORTED;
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
        VkSamplerYcbcrConversionInfo with = {.sType = VK_STRUCTURE_TYPE_SAMPLER_YCBCR_CONVERSION_INFO, .conversion = d->pipe.conversion};
        VkImageViewCreateInfo vci = {.sType = VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO, .pNext = &with, .image = p->image, .viewType = VK_IMAGE_VIEW_TYPE_2D, .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1}};
        r = vkCreateImageView(gpu.dev, &vci, NULL, &p->view);
    }
    if (r == VK_SUCCESS) {
        VkDescriptorSetAllocateInfo dai = {.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO, .descriptorPool = d->pipe.pool, .descriptorSetCount = 1, .pSetLayouts = &d->pipe.set_layout};
        r = vkAllocateDescriptorSets(gpu.dev, &dai, &p->set);
    }
    if (r == VK_SUCCESS) return p;
    LOGW("can't read a decoded picture %ux%u: %d", p->desc.width, p->desc.height, r);
    picture_free(d, p);
    return NULL;
}

static int copy_on_gpu(struct decoder *d, AImage *image, struct target *to) {
    AHardwareBuffer *ahb;
    AImageCropRect crop = {0};
    if (AImage_getHardwareBuffer(image, &ahb) != AMEDIA_OK) return 0;
    AImage_getCropRect(image, &crop);
    VkBool32 deep = to->deep != 0;
    struct picture *p = picture_of(d, ahb, deep);
    if (!p) return 0;
    VkDescriptorImageInfo in = {.imageView = p->view, .imageLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
    VkDescriptorBufferInfo out = {.buffer = (VkBuffer) to->buffer, .range = VK_WHOLE_SIZE};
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
        {1.0f / (float) p->desc.width, 1.0f / (float) p->desc.height}, {crop.left, crop.top}, {(int32_t) to->width, (int32_t) to->height}, to->stride / 4, to->uv_offset / 4,
    };
    VkCommandBufferBeginInfo begin = {.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO, .flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT};
    vkBeginCommandBuffer(d->cmd, &begin);
    VkImageMemoryBarrier take = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER, .dstAccessMask = VK_ACCESS_SHADER_READ_BIT, .oldLayout = VK_IMAGE_LAYOUT_UNDEFINED, .newLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
        .srcQueueFamilyIndex = VK_QUEUE_FAMILY_FOREIGN_EXT, .dstQueueFamilyIndex = gpu.family, .image = p->image, .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1},
    };
    vkCmdPipelineBarrier(d->cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, 0, NULL, 0, NULL, 1, &take);
    vkCmdBindPipeline(d->cmd, VK_PIPELINE_BIND_POINT_COMPUTE, d->pipe.pipeline);
    vkCmdBindDescriptorSets(d->cmd, VK_PIPELINE_BIND_POINT_COMPUTE, d->pipe.layout, 0, 1, &p->set, 0, NULL);
    vkCmdPushConstants(d->cmd, d->pipe.layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof place, &place);
    uint32_t across = deep ? 32 : 64;
    vkCmdDispatch(d->cmd, (to->width + across - 1) / across, (to->height + 15) / 16, 1);
    VkBufferMemoryBarrier give = {
        .sType = VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER, .srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT, .srcQueueFamilyIndex = gpu.family, .dstQueueFamilyIndex = VK_QUEUE_FAMILY_FOREIGN_EXT, .buffer = (VkBuffer) to->buffer, .size = VK_WHOLE_SIZE,
    };
    vkCmdPipelineBarrier(d->cmd, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, 0, 0, NULL, 1, &give, 0, NULL);
    vkEndCommandBuffer(d->cmd);
    VkSubmitInfo submit = {.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO, .commandBufferCount = 1, .pCommandBuffers = &d->cmd};
    vkResetFences(gpu.dev, 1, &d->fence);
    pthread_mutex_lock(&queueLock);
    VkResult r = vkQueueSubmit(gpu.queue, 1, &submit, d->fence);
    pthread_mutex_unlock(&queueLock);
    if (r == VK_SUCCESS) r = vkWaitForFences(gpu.dev, 1, &d->fence, VK_TRUE, COPY_WAIT_NS);
    if (r != VK_SUCCESS) LOGW("copying a picture: %d", r);
    return r == VK_SUCCESS;
}

static void copy_on_cpu(struct decoder *d, const uint8_t *from, size_t size, struct target *to) {
    size_t row = (size_t) to->width * (to->deep ? 2 : 1), stride = (size_t) d->stride, chroma = stride * (size_t) d->slice;
    struct dma_buf_sync sync = {.flags = DMA_BUF_SYNC_START | DMA_BUF_SYNC_WRITE};
    ioctl(to->fd, DMA_BUF_IOCTL_SYNC, &sync);
    for (uint32_t y = 0; y < to->height && y * stride + row <= size; y++) memcpy(to->map + (size_t) y * to->stride, from + y * stride, row);
    for (uint32_t y = 0; y < (to->height + 1) / 2 && chroma + y * stride + row <= size; y++) memcpy(to->map + to->uv_offset + (size_t) y * to->stride, from + chroma + y * stride, row);
    sync.flags = DMA_BUF_SYNC_END | DMA_BUF_SYNC_WRITE;
    ioctl(to->fd, DMA_BUF_IOCTL_SYNC, &sync);
}

static void image_arrived(void *context, AImageReader *reader) {
    struct decoder *d = context;
    pthread_mutex_lock(&d->arrival);
    d->available++;
    pthread_cond_signal(&d->arrived);
    pthread_mutex_unlock(&d->arrival);
}

static AImage *next_image(struct decoder *d) {
    struct timespec until;
    clock_gettime(CLOCK_REALTIME, &until);
    until.tv_nsec += IMAGE_WAIT_MS * 1000000l;
    until.tv_sec += until.tv_nsec / 1000000000;
    until.tv_nsec %= 1000000000;
    pthread_mutex_lock(&d->arrival);
    int r = 0;
    while (!d->available && r == 0) r = pthread_cond_timedwait(&d->arrived, &d->arrival, &until);
    int have = d->available > 0;
    if (have) d->available--;
    pthread_mutex_unlock(&d->arrival);
    AImage *image = NULL;
    if (have) AImageReader_acquireNextImage(d->images, &image);
    return image;
}

static void learn_shape(struct decoder *d) {
    AMediaFormat *f = AMediaCodec_getOutputFormat(d->media);
    if (!f) return;
    int32_t color = 0;
    struct shape s = {.width = (int32_t) d->width, .height = (int32_t) d->height};
    AMediaFormat_getInt32(f, AMEDIAFORMAT_KEY_WIDTH, &s.width);
    AMediaFormat_getInt32(f, AMEDIAFORMAT_KEY_HEIGHT, &s.height);
    AMediaFormat_getInt32(f, AMEDIAFORMAT_KEY_COLOR_FORMAT, &color);
    if (!AMediaFormat_getRect(f, AMEDIAFORMAT_KEY_DISPLAY_CROP, &s.left, &s.top, &s.right, &s.bottom)) {
        s.right = s.width - 1;
        s.bottom = s.height - 1;
    }
    d->stride = s.width;
    d->slice = s.height;
    AMediaFormat_getInt32(f, AMEDIAFORMAT_KEY_STRIDE, &d->stride);
    AMediaFormat_getInt32(f, AMEDIAFORMAT_KEY_SLICE_HEIGHT, &d->slice);
    if (!d->images && color != COLOR_NV12 && color != COLOR_P010) {
        LOGW("pictures in color format %d can't be used", color);
        d->stride = 0;
    }
    d->shape = s;
    LOGI("pictures %dx%d, shown %d,%d-%d,%d", s.width, s.height, s.left, s.top, s.right, s.bottom);
    AMediaFormat_delete(f);
}

static int open_gpu(struct decoder *d) {
    pthread_once(&once, start_gpu);
    if (!gpu.ready) return 0;
    VkCommandPoolCreateInfo pci = {.sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO, .flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT, .queueFamilyIndex = gpu.family};
    VkFenceCreateInfo fci = {.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
    if (vkCreateCommandPool(gpu.dev, &pci, NULL, &d->commands) != VK_SUCCESS || vkCreateFence(gpu.dev, &fci, NULL, &d->fence) != VK_SUCCESS) return 0;
    VkCommandBufferAllocateInfo cai = {.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO, .commandPool = d->commands, .level = VK_COMMAND_BUFFER_LEVEL_PRIMARY, .commandBufferCount = 1};
    return vkAllocateCommandBuffers(gpu.dev, &cai, &d->cmd) == VK_SUCCESS;
}

void decoder_names(int codec, const char *name) {
    names[codec] = name ? strdup(name) : NULL;
}

int decoder_known(int codec) {
    return codec >= 0 && codec < CODECS && names[codec];
}

struct decoder *decoder_open(int codec, uint32_t width, uint32_t height, int deep, int flags) {
    if (!decoder_known(codec) || width < 16 || height < 16 || width > 8192 || height > 8192) return NULL;
    struct decoder *d = calloc(1, sizeof *d);
    if (!d) return NULL;
    *d = (struct decoder) {.codec = codec, .flags = flags, .width = width, .height = height};
    pthread_mutex_init(&d->arrival, NULL);
    pthread_cond_init(&d->arrived, NULL);
    d->media = AMediaCodec_createCodecByName(names[codec]);
    ANativeWindow *window = NULL;
    if (d->media && open_gpu(d) && AImageReader_newWithUsage((int32_t) width, (int32_t) height, AIMAGE_FORMAT_PRIVATE, AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE, IMAGES_AT_ONCE, &d->images) == AMEDIA_OK) {
        AImageReader_ImageListener listener = {d, image_arrived};
        AImageReader_setImageListener(d->images, &listener);
        AImageReader_getWindow(d->images, &window);
    }
    AMediaFormat *f = AMediaFormat_new();
    uint32_t area = width * height;
    AMediaFormat_setString(f, AMEDIAFORMAT_KEY_MIME, mimes[codec]);
    AMediaFormat_setInt32(f, AMEDIAFORMAT_KEY_WIDTH, (int32_t) width);
    AMediaFormat_setInt32(f, AMEDIAFORMAT_KEY_HEIGHT, (int32_t) height);
    AMediaFormat_setInt32(f, AMEDIAFORMAT_KEY_MAX_INPUT_SIZE, (int32_t) (area < 1u << 22 ? 1u << 22 : area));
    AMediaFormat_setInt32(f, "low-latency", 1);
    AMediaFormat_setInt32(f, "priority", 0);
    AMediaFormat_setInt32(f, "allow-frame-drop", 0);
    if (flags & AS_DECODED) {
        AMediaFormat_setInt32(f, "vendor.qti-ext-dec-low-latency.enable", 1);
        AMediaFormat_setInt32(f, "vendor.qti-ext-dec-picture-order.enable", 1);
    }
    if (!window) AMediaFormat_setInt32(f, AMEDIAFORMAT_KEY_COLOR_FORMAT, deep ? COLOR_P010 : COLOR_NV12);
    media_status_t r = d->media ? AMediaCodec_configure(d->media, f, window, NULL, 0) : AMEDIA_ERROR_UNKNOWN;
    if (r == AMEDIA_OK) r = AMediaCodec_start(d->media);
    LOGI("%s %ux%u%s: %s, %d", names[codec], width, height, deep ? " 10 bit" : "", window ? "pictures go by GPU" : "pictures go by CPU", r);
    AMediaFormat_delete(f);
    if (r == AMEDIA_OK) return d;
    decoder_close(d);
    return NULL;
}

void decoder_close(struct decoder *d) {
    if (!d) return;
    if (d->media) {
        AMediaCodec_stop(d->media);
        AMediaCodec_delete(d->media);
    }
    if (d->images) AImageReader_setImageListener(d->images, NULL);
    for (int i = 0; i < PICTURES; i++) picture_free(d, &d->pictures[i]);
    if (d->images) AImageReader_delete(d->images);
    if (gpu.ready) {
        struct pipe *p = &d->pipe;
        if (p->pipeline) vkDestroyPipeline(gpu.dev, p->pipeline, NULL);
        if (p->pool) vkDestroyDescriptorPool(gpu.dev, p->pool, NULL);
        if (p->layout) vkDestroyPipelineLayout(gpu.dev, p->layout, NULL);
        if (p->set_layout) vkDestroyDescriptorSetLayout(gpu.dev, p->set_layout, NULL);
        if (p->sampler) vkDestroySampler(gpu.dev, p->sampler, NULL);
        if (p->conversion) vkDestroySamplerYcbcrConversion(gpu.dev, p->conversion, NULL);
        if (d->fence) vkDestroyFence(gpu.dev, d->fence, NULL);
        if (d->commands) vkDestroyCommandPool(gpu.dev, d->commands, NULL);
    }
    pthread_mutex_destroy(&d->arrival);
    pthread_cond_destroy(&d->arrived);
    free(d);
}

uint8_t *decoder_room(struct decoder *d, size_t size, size_t *index, const atomic_int *stop) {
    ssize_t i = -1;
    while (i < 0 && !atomic_load(stop)) {
        i = AMediaCodec_dequeueInputBuffer(d->media, WAIT_US);
        if (i < 0 && i != AMEDIACODEC_INFO_TRY_AGAIN_LATER) return NULL;
    }
    if (i < 0) return NULL;
    size_t room = 0;
    uint8_t *to = AMediaCodec_getInputBuffer(d->media, (size_t) i, &room);
    if (!to || size > room) {
        LOGW("a unit of %zu bytes doesn't fit %zu", size, room);
        AMediaCodec_queueInputBuffer(d->media, (size_t) i, 0, 0, 0, 0);
        return NULL;
    }
    *index = (size_t) i;
    return to;
}

int decoder_queue(struct decoder *d, size_t index, size_t size, uint64_t time) {
    return AMediaCodec_queueInputBuffer(d->media, index, 0, size, time, 0) == AMEDIA_OK;
}

int decoder_end(struct decoder *d, const atomic_int *stop) {
    size_t index;
    return decoder_room(d, 0, &index, stop) && AMediaCodec_queueInputBuffer(d->media, index, 0, 0, 0, AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM) == AMEDIA_OK;
}

int decoder_flush(struct decoder *d) {
    return AMediaCodec_flush(d->media) == AMEDIA_OK;
}

static int deep_image(AImage *image) {
    AHardwareBuffer *ahb;
    AHardwareBuffer_Desc desc;
    if (AImage_getHardwareBuffer(image, &ahb) != AMEDIA_OK) return 0;
    AHardwareBuffer_describe(ahb, &desc);
    return desc.format == AHARDWAREBUFFER_FORMAT_YCbCr_P010 || desc.format == QCOM_TP10_COMPRESSED || desc.format == QCOM_P010;
}

int decoder_next(struct decoder *d, struct next *out) {
    AMediaCodecBufferInfo info;
    *out = (struct next) {0};
    ssize_t index = AMediaCodec_dequeueOutputBuffer(d->media, &info, WAIT_US);
    if (index == AMEDIACODEC_INFO_TRY_AGAIN_LATER || index == AMEDIACODEC_INFO_OUTPUT_BUFFERS_CHANGED) return out->kind = NEXT_NOTHING;
    if (index == AMEDIACODEC_INFO_OUTPUT_FORMAT_CHANGED) {
        learn_shape(d);
        return out->kind = NEXT_SHAPE;
    }
    if (index < 0) {
        LOGW("decoder: %zd", index);
        return out->kind = NEXT_BROKEN;
    }
    if (info.flags & AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM && info.size <= 0) {
        AMediaCodec_releaseOutputBuffer(d->media, (size_t) index, false);
        return out->kind = NEXT_END;
    }
    out->kind = NEXT_PICTURE;
    out->time = (uint64_t) info.presentationTimeUs;
    out->index = (size_t) index;
    if (d->images) {
        if (AMediaCodec_releaseOutputBufferAtTime(d->media, (size_t) index, (int64_t) out->time * 1000) == AMEDIA_OK) out->image = next_image(d);
        out->deep = out->image && deep_image(out->image);
        return out->kind;
    }
    size_t size = 0;
    const uint8_t *from = AMediaCodec_getOutputBuffer(d->media, (size_t) index, &size);
    if (from && d->stride) {
        out->bytes = from + info.offset;
        out->size = (size_t) info.size;
    }
    return out->kind;
}

struct shape decoder_shape(struct decoder *d) {
    return d->shape;
}

int decoder_copy(struct decoder *d, const struct next *from, struct target *to) {
    if (from->image) return copy_on_gpu(d, from->image, to);
    if (!from->bytes || !to->map) return 0;
    copy_on_cpu(d, from->bytes, from->size, to);
    return 1;
}

void decoder_done(struct decoder *d, struct next *from) {
    if (from->kind != NEXT_PICTURE) return;
    if (from->image) AImage_delete(from->image);
    else if (!d->images) AMediaCodec_releaseOutputBuffer(d->media, from->index, false);
    *from = (struct next) {0};
}

void target_close(struct target *t) {
    if (t->buffer) vkDestroyBuffer(gpu.dev, (VkBuffer) t->buffer, NULL);
    if (t->memory) vkFreeMemory(gpu.dev, (VkDeviceMemory) t->memory, NULL);
    if (t->map) munmap(t->map, t->size);
    if (t->size) close(t->fd);
    *t = (struct target) {.fd = -1};
}

int target_open(struct decoder *d, struct target *t) {
    off_t size = lseek(t->fd, 0, SEEK_END);
    uint64_t chroma = (uint64_t) t->stride * ((t->height + 1) / 2);
    if (t->stride % 4 || t->uv_offset % 4 || !t->size || size < (off_t) t->size || t->uv_offset + chroma > t->size || (uint64_t) t->stride * t->height > t->uv_offset) {
        LOGW("a surface %ux%u doesn't fit its %lld bytes", t->width, t->height, (long long) size);
        return 0;
    }
    if (!d->images) {
        t->map = mmap(NULL, t->size, PROT_READ | PROT_WRITE, MAP_SHARED, t->fd, 0);
        if (t->map == MAP_FAILED) t->map = NULL;
        return t->map != NULL;
    }
    VkBuffer buffer = VK_NULL_HANDLE;
    VkDeviceMemory memory = VK_NULL_HANDLE;
    VkExternalMemoryBufferCreateInfo external = {.sType = VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_BUFFER_CREATE_INFO, .handleTypes = VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT};
    VkBufferCreateInfo bci = {.sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO, .pNext = &external, .size = (VkDeviceSize) size, .usage = VK_BUFFER_USAGE_STORAGE_BUFFER_BIT};
    VkMemoryFdPropertiesKHR props = {.sType = VK_STRUCTURE_TYPE_MEMORY_FD_PROPERTIES_KHR};
    VkResult r = vkCreateBuffer(gpu.dev, &bci, NULL, &buffer);
    if (r == VK_SUCCESS) r = gpu.fdProps(gpu.dev, VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT, t->fd, &props);
    if (r == VK_SUCCESS) {
        VkMemoryRequirements need;
        vkGetBufferMemoryRequirements(gpu.dev, buffer, &need);
        int type = memory_type(props.memoryTypeBits & need.memoryTypeBits), own = fcntl(t->fd, F_DUPFD_CLOEXEC, 0);
        VkImportMemoryFdInfoKHR from = {.sType = VK_STRUCTURE_TYPE_IMPORT_MEMORY_FD_INFO_KHR, .handleType = VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT, .fd = own};
        VkMemoryAllocateInfo mai = {.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO, .pNext = &from, .allocationSize = (VkDeviceSize) size, .memoryTypeIndex = (uint32_t) type};
        r = type < 0 ? VK_ERROR_FEATURE_NOT_PRESENT : vkAllocateMemory(gpu.dev, &mai, NULL, &memory);
        if (r != VK_SUCCESS) close(own);
    }
    if (r == VK_SUCCESS) r = vkBindBufferMemory(gpu.dev, buffer, memory, 0);
    t->buffer = (void *) buffer;
    t->memory = (void *) memory;
    if (r != VK_SUCCESS) LOGW("can't import a surface: %d", r);
    return r == VK_SUCCESS;
}
