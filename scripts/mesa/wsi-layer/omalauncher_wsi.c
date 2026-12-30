// SPDX-License-Identifier: MIT
#define _GNU_SOURCE
#define VK_USE_PLATFORM_WAYLAND_KHR
#include <errno.h>
#include <poll.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <time.h>
#include <unistd.h>
#include <vulkan/vk_layer.h>
#include <vulkan/vulkan.h>
#include <wayland-client.h>

#include "panvk_import.h"

#define EXPORT __attribute__((visibility("default")))
#define MAX_IMAGES 8
#define MAX_MODIFIERS 16
#define MAX_PLANES 4
#define MAX_TABLES 16
#define MAX_SURFACES 64
#define WSI_MAGIC 0x49535741u
#define WSI_FLAG_MAILBOX 1u
#define WSI_FLAG_X11 2u
#define WSI_SHOWS_TEN_BITS 1u
#define WSI_SHOWS_HDR10 2u
#define WSI_SHOWS_SCRGB 4u
#define QUERY_WAIT_MS 1000
#define TEN_BITS VK_FORMAT_A2B10G10R10_UNORM_PACK32
#define HALF_FLOATS VK_FORMAT_R16G16B16A16_SFLOAT
#define SCRGB VK_COLOR_SPACE_EXTENDED_SRGB_LINEAR_EXT
#define XLIB_SURFACE_INFO ((VkStructureType) 1000004000)
#define XCB_SURFACE_INFO ((VkStructureType) 1000005000)

enum { OP_CREATE = 1, OP_PRESENT = 2, OP_RELEASE = 3, OP_SHOWN = 4, OP_CREATE_V2 = 5, OP_QUERY = 6, OP_HDR_METADATA = 7 };

struct message {
    uint32_t magic, op, a, b, c, d, e, f;
};

struct create_request {
    uint32_t magic, op, target_id, width, height, count, flags, vk_format, modifier_count, colour_space;
    uint64_t modifiers[MAX_MODIFIERS];
};

struct create_response {
    uint32_t magic, op, count, flags, plane_count, linear;
    uint64_t modifier;
    uint32_t offsets[MAX_PLANES];
    uint32_t pitches[MAX_PLANES];
};

struct xlib_surface_info {
    VkStructureType sType;
    const void *pNext;
    VkFlags flags;
    void *dpy;
    unsigned long window;
};

struct xcb_surface_info {
    VkStructureType sType;
    const void *pNext;
    VkFlags flags;
    void *connection;
    uint32_t window;
};

typedef VkResult(VKAPI_PTR *create_xlib_surface_function)(VkInstance, const struct xlib_surface_info *, const VkAllocationCallbacks *,
                                                          VkSurfaceKHR *);
typedef VkResult(VKAPI_PTR *create_xcb_surface_function)(VkInstance, const struct xcb_surface_info *, const VkAllocationCallbacks *,
                                                         VkSurfaceKHR *);

#define INSTANCE_FUNCTIONS(F)                  \
    F(DestroyInstance)                         \
    F(EnumerateDeviceExtensionProperties)      \
    F(GetPhysicalDeviceProperties)             \
    F(GetPhysicalDeviceFormatProperties2)      \
    F(CreateWaylandSurfaceKHR)                 \
    F(DestroySurfaceKHR)                       \
    F(GetPhysicalDeviceSurfaceCapabilities2KHR)\
    F(GetPhysicalDeviceSurfaceFormatsKHR)      \
    F(GetPhysicalDeviceSurfaceFormats2KHR)

#define DEVICE_FUNCTIONS(F)          \
    F(DestroyDevice)                 \
    F(CreateSwapchainKHR)            \
    F(DestroySwapchainKHR)           \
    F(GetSwapchainImagesKHR)         \
    F(AcquireNextImageKHR)           \
    F(AcquireNextImage2KHR)          \
    F(QueuePresentKHR)               \
    F(QueueSubmit)                   \
    F(CreateImage)                   \
    F(DestroyImage)                  \
    F(GetImageMemoryRequirements)    \
    F(AllocateMemory)                \
    F(FreeMemory)                    \
    F(BindImageMemory)               \
    F(GetMemoryFdPropertiesKHR)      \
    F(CreateFence)                   \
    F(DestroyFence)                  \
    F(GetFenceFdKHR)                 \
    F(ImportFenceFdKHR)              \
    F(ImportSemaphoreFdKHR)          \
    F(WaitForPresentKHR)             \
    F(SetHdrMetadataEXT)             \
    F(GetSwapchainStatusKHR)

#define MEMBER(name) PFN_vk##name name;

#define PRESENT_ID_2 ((VkStructureType) 1000479001)

struct present_wait2 {
    VkStructureType type;
    const void *next;
    uint64_t id;
    uint64_t timeout;
};

#define PRESENT_TIMING_CAPABILITIES ((VkStructureType) 1000208008)
#define SWAPCHAIN_PRESENT_TIMING_BIT 0x200u

struct present_timing_capabilities {
    VkStructureType type;
    void *next;
    VkBool32 timing, absolute_time, relative_time;
    VkFlags stages;
};

typedef VkResult(VKAPI_PTR *wait_for_present2_function)(VkDevice, VkSwapchainKHR, const struct present_wait2 *);

struct instance {
    void *key;
    VkInstance handle;
    PFN_vkGetInstanceProcAddr next;
    create_xlib_surface_function CreateXlibSurfaceKHR;
    create_xcb_surface_function CreateXcbSurfaceKHR;
    int names_colour_spaces;
    INSTANCE_FUNCTIONS(MEMBER)
};

struct device {
    void *key;
    VkDevice handle;
    VkPhysicalDevice physical;
    PFN_vkGetDeviceProcAddr next;
    int ours;
    wait_for_present2_function WaitForPresent2;
    PFN_vkReleaseSwapchainImagesEXT ReleaseImages;
    DEVICE_FUNCTIONS(MEMBER)
};

struct surface {
    VkSurfaceKHR handle;
    struct wl_display *display;
    struct wl_surface *surface;
    uint32_t xid;
};

struct image {
    VkImage image;
    VkDeviceMemory memory;
    VkFence fence;
    int release_fd;
    int busy;
};

struct swapchain {
    struct swapchain *next;
    struct wl_display *display;
    struct wl_surface *surface;
    int socket;
    int mailbox;
    int tells_shown;
    uint64_t shown_id;
    uint32_t count;
    struct image images[MAX_IMAGES];
    int reading;
    int closed;
    pthread_mutex_t lock;
    pthread_cond_t changed;
};

static struct instance instances[MAX_TABLES];
static struct device devices[MAX_TABLES];
static struct surface surfaces[MAX_SURFACES];
static struct swapchain *swapchains;
static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;

static void *key_of(const void *handle) { return *(void *const *) handle; }

static struct instance *instance_of(const void *handle) {
    for (int i = 0; i < MAX_TABLES; i++) {
        if (instances[i].key == key_of(handle)) return &instances[i];
    }
    return NULL;
}

static struct device *device_of(const void *handle) {
    for (int i = 0; i < MAX_TABLES; i++) {
        if (devices[i].key == key_of(handle)) return &devices[i];
    }
    return NULL;
}

static struct surface *surface_of(VkSurfaceKHR handle) {
    for (int i = 0; i < MAX_SURFACES; i++) {
        if (surfaces[i].handle == handle) return &surfaces[i];
    }
    return NULL;
}

static struct swapchain *ours(VkSwapchainKHR handle) {
    pthread_mutex_lock(&lock);
    struct swapchain *s = swapchains;
    while (s && s != (struct swapchain *) (uintptr_t) handle) s = s->next;
    pthread_mutex_unlock(&lock);
    return s;
}

static const char *const needed[] = {
    VK_KHR_EXTERNAL_MEMORY_FD_EXTENSION_NAME,
    VK_EXT_EXTERNAL_MEMORY_DMA_BUF_EXTENSION_NAME,
    VK_EXT_IMAGE_DRM_FORMAT_MODIFIER_EXTENSION_NAME,
    VK_KHR_EXTERNAL_SEMAPHORE_FD_EXTENSION_NAME,
    VK_KHR_EXTERNAL_FENCE_FD_EXTENSION_NAME,
};
#define NEEDED (sizeof needed / sizeof needed[0])

static const char *missing(struct instance *in, VkPhysicalDevice physical) {
    VkPhysicalDeviceProperties properties;
    in->GetPhysicalDeviceProperties(physical, &properties);
    if (properties.deviceType == VK_PHYSICAL_DEVICE_TYPE_CPU) return "a GPU";
    uint32_t count = 0;
    in->EnumerateDeviceExtensionProperties(physical, NULL, &count, NULL);
    VkExtensionProperties *all = calloc(count, sizeof *all);
    if (!all) return "memory";
    in->EnumerateDeviceExtensionProperties(physical, NULL, &count, all);
    const char *absent = NULL;
    for (size_t n = 0; n < NEEDED && !absent; n++) {
        uint32_t i = 0;
        while (i < count && strcmp(all[i].extensionName, needed[n]) != 0) i++;
        if (i == count) absent = needed[n];
    }
    free(all);
    return absent;
}

static int supported(struct instance *in, VkPhysicalDevice physical) { return missing(in, physical) == NULL; }

static int expects_colour_spaces_unasked(const VkApplicationInfo *app) {
    return app && app->pEngineName && strcmp(app->pEngineName, "vkd3d") == 0;
}

static int names_colour_spaces(const VkInstanceCreateInfo *info) {
    for (uint32_t e = 0; e < info->enabledExtensionCount; e++) {
        if (strcmp(info->ppEnabledExtensionNames[e], VK_EXT_SWAPCHAIN_COLOR_SPACE_EXTENSION_NAME) == 0) return 1;
    }
    return expects_colour_spaces_unasked(info->pApplicationInfo);
}

static VKAPI_ATTR VkResult VKAPI_CALL create_instance(const VkInstanceCreateInfo *info, const VkAllocationCallbacks *allocator,
                                                      VkInstance *instance) {
    VkLayerInstanceCreateInfo *chain = (VkLayerInstanceCreateInfo *) info->pNext;
    while (chain && !(chain->sType == VK_STRUCTURE_TYPE_LOADER_INSTANCE_CREATE_INFO && chain->function == VK_LAYER_LINK_INFO)) {
        chain = (VkLayerInstanceCreateInfo *) chain->pNext;
    }
    if (!chain) return VK_ERROR_INITIALIZATION_FAILED;
    PFN_vkGetInstanceProcAddr next = chain->u.pLayerInfo->pfnNextGetInstanceProcAddr;
    chain->u.pLayerInfo = chain->u.pLayerInfo->pNext;
    PFN_vkCreateInstance create = (PFN_vkCreateInstance) next(NULL, "vkCreateInstance");
    VkResult result = create(info, allocator, instance);
    if (result != VK_SUCCESS) return result;
    pthread_mutex_lock(&lock);
    for (int i = 0; i < MAX_TABLES; i++) {
        if (instances[i].key) continue;
        struct instance *in = &instances[i];
        in->handle = *instance;
        in->next = next;
#define LOAD(name) in->name = (PFN_vk##name) next(*instance, "vk" #name);
        INSTANCE_FUNCTIONS(LOAD)
#undef LOAD
        in->CreateXlibSurfaceKHR = (create_xlib_surface_function) next(*instance, "vkCreateXlibSurfaceKHR");
        in->CreateXcbSurfaceKHR = (create_xcb_surface_function) next(*instance, "vkCreateXcbSurfaceKHR");
        in->names_colour_spaces = names_colour_spaces(info);
        in->key = key_of(*instance);
        break;
    }
    pthread_mutex_unlock(&lock);
    return VK_SUCCESS;
}

static VKAPI_ATTR void VKAPI_CALL destroy_instance(VkInstance instance, const VkAllocationCallbacks *allocator) {
    if (!instance) return;
    struct instance *in = instance_of(instance);
    if (!in) return;
    PFN_vkDestroyInstance destroy = in->DestroyInstance;
    in->key = NULL;
    destroy(instance, allocator);
}

static VKAPI_ATTR VkResult VKAPI_CALL create_device(VkPhysicalDevice physical, const VkDeviceCreateInfo *info,
                                                    const VkAllocationCallbacks *allocator, VkDevice *device) {
    VkLayerDeviceCreateInfo *chain = (VkLayerDeviceCreateInfo *) info->pNext;
    while (chain && !(chain->sType == VK_STRUCTURE_TYPE_LOADER_DEVICE_CREATE_INFO && chain->function == VK_LAYER_LINK_INFO)) {
        chain = (VkLayerDeviceCreateInfo *) chain->pNext;
    }
    struct instance *in = instance_of(physical);
    if (!chain || !in) return VK_ERROR_INITIALIZATION_FAILED;
    PFN_vkGetInstanceProcAddr next_instance = chain->u.pLayerInfo->pfnNextGetInstanceProcAddr;
    PFN_vkGetDeviceProcAddr next = chain->u.pLayerInfo->pfnNextGetDeviceProcAddr;
    chain->u.pLayerInfo = chain->u.pLayerInfo->pNext;

    int swapchain_wanted = 0;
    for (uint32_t i = 0; i < info->enabledExtensionCount; i++) {
        if (strcmp(info->ppEnabledExtensionNames[i], VK_KHR_SWAPCHAIN_EXTENSION_NAME) == 0) swapchain_wanted = 1;
    }
    int use = swapchain_wanted && supported(in, physical);
    panvk_import_prepare();
    VkDeviceCreateInfo changed = *info;
    const char **names = calloc(info->enabledExtensionCount + NEEDED, sizeof *names);
    if (!names) return VK_ERROR_OUT_OF_HOST_MEMORY;
    uint32_t count = info->enabledExtensionCount;
    if (count) memcpy(names, info->ppEnabledExtensionNames, count * sizeof *names);
    for (size_t n = 0; use && n < NEEDED; n++) {
        uint32_t i = 0;
        while (i < count && strcmp(names[i], needed[n]) != 0) i++;
        if (i == count) names[count++] = needed[n];
    }
    changed.ppEnabledExtensionNames = names;
    changed.enabledExtensionCount = count;

    PFN_vkCreateDevice create = (PFN_vkCreateDevice) next_instance(in->handle, "vkCreateDevice");
    VkResult result = create(physical, &changed, allocator, device);
    free(names);
    if (result != VK_SUCCESS) return result;
    pthread_mutex_lock(&lock);
    for (int i = 0; i < MAX_TABLES; i++) {
        if (devices[i].key) continue;
        struct device *d = &devices[i];
        d->handle = *device;
        d->physical = physical;
        d->next = next;
        d->ours = use;
#define LOAD(name) d->name = (PFN_vk##name) next(*device, "vk" #name);
        DEVICE_FUNCTIONS(LOAD)
#undef LOAD
        d->WaitForPresent2 = (wait_for_present2_function) next(*device, "vkWaitForPresent2KHR");
        d->ReleaseImages = (PFN_vkReleaseSwapchainImagesEXT) next(*device, "vkReleaseSwapchainImagesKHR");
        if (!d->ReleaseImages) d->ReleaseImages = (PFN_vkReleaseSwapchainImagesEXT) next(*device, "vkReleaseSwapchainImagesEXT");
        d->key = key_of(*device);
        break;
    }
    pthread_mutex_unlock(&lock);
    return VK_SUCCESS;
}

static VKAPI_ATTR void VKAPI_CALL destroy_device(VkDevice device, const VkAllocationCallbacks *allocator) {
    if (!device) return;
    struct device *d = device_of(device);
    if (!d) return;
    PFN_vkDestroyDevice destroy = d->DestroyDevice;
    d->key = NULL;
    destroy(device, allocator);
}

static VKAPI_ATTR VkResult VKAPI_CALL create_wayland_surface(VkInstance instance, const VkWaylandSurfaceCreateInfoKHR *info,
                                                             const VkAllocationCallbacks *allocator, VkSurfaceKHR *surface) {
    struct instance *in = instance_of(instance);
    VkResult result = in->CreateWaylandSurfaceKHR(instance, info, allocator, surface);
    if (result != VK_SUCCESS) return result;
    pthread_mutex_lock(&lock);
    struct surface *slot = surface_of(VK_NULL_HANDLE);
    if (slot) *slot = (struct surface) {*surface, info->display, info->surface, 0};
    pthread_mutex_unlock(&lock);
    return result;
}

static VKAPI_ATTR VkResult VKAPI_CALL create_xlib_surface(VkInstance instance, const struct xlib_surface_info *info,
                                                          const VkAllocationCallbacks *allocator, VkSurfaceKHR *surface) {
    struct instance *in = instance_of(instance);
    VkResult result = in->CreateXlibSurfaceKHR(instance, info, allocator, surface);
    if (result != VK_SUCCESS) return result;
    pthread_mutex_lock(&lock);
    struct surface *slot = surface_of(VK_NULL_HANDLE);
    if (slot && info && info->sType == XLIB_SURFACE_INFO && info->window) {
        *slot = (struct surface) {*surface, NULL, NULL, (uint32_t) info->window};
    }
    pthread_mutex_unlock(&lock);
    return result;
}

static VKAPI_ATTR VkResult VKAPI_CALL create_xcb_surface(VkInstance instance, const struct xcb_surface_info *info,
                                                         const VkAllocationCallbacks *allocator, VkSurfaceKHR *surface) {
    struct instance *in = instance_of(instance);
    VkResult result = in->CreateXcbSurfaceKHR(instance, info, allocator, surface);
    if (result != VK_SUCCESS) return result;
    pthread_mutex_lock(&lock);
    struct surface *slot = surface_of(VK_NULL_HANDLE);
    if (slot && info && info->sType == XCB_SURFACE_INFO && info->window) {
        *slot = (struct surface) {*surface, NULL, NULL, info->window};
    }
    pthread_mutex_unlock(&lock);
    return result;
}

static VKAPI_ATTR void VKAPI_CALL destroy_surface(VkInstance instance, VkSurfaceKHR surface, const VkAllocationCallbacks *allocator) {
    pthread_mutex_lock(&lock);
    struct surface *slot = surface ? surface_of(surface) : NULL;
    if (slot) slot->handle = VK_NULL_HANDLE;
    pthread_mutex_unlock(&lock);
    instance_of(instance)->DestroySurfaceKHR(instance, surface, allocator);
}

static VKAPI_ATTR VkResult VKAPI_CALL surface_capabilities2(VkPhysicalDevice physical, const VkPhysicalDeviceSurfaceInfo2KHR *info,
                                                            VkSurfaceCapabilities2KHR *capabilities) {
    struct instance *in = instance_of(physical);
    VkResult result = in->GetPhysicalDeviceSurfaceCapabilities2KHR(physical, info, capabilities);
    if (!surface_of(info->surface) || !supported(in, physical)) return result;
    VkBaseOutStructure *p = capabilities->pNext;
    while (p && p->sType != PRESENT_TIMING_CAPABILITIES) p = p->pNext;
    if (p) {
        struct present_timing_capabilities *offered = (struct present_timing_capabilities *) p;
        offered->timing = offered->absolute_time = offered->relative_time = VK_FALSE;
        offered->stages = 0;
    }
    return result;
}

static int send_bytes(int socket_fd, const void *bytes, size_t size, int fd) {
    struct iovec part = {(void *) bytes, size};
    char control[CMSG_SPACE(sizeof(int))] = {0};
    struct msghdr header = {.msg_iov = &part, .msg_iovlen = 1};
    if (fd >= 0) {
        header.msg_control = control;
        header.msg_controllen = sizeof control;
        struct cmsghdr *c = CMSG_FIRSTHDR(&header);
        c->cmsg_level = SOL_SOCKET;
        c->cmsg_type = SCM_RIGHTS;
        c->cmsg_len = CMSG_LEN(sizeof(int));
        memcpy(CMSG_DATA(c), &fd, sizeof(int));
    }
    return sendmsg(socket_fd, &header, MSG_NOSIGNAL) == (ssize_t) size;
}

static int send_message(int socket_fd, struct message m, int fd) {
    return send_bytes(socket_fd, &m, sizeof m, fd);
}

static int receive_bytes(int socket_fd, void *buf, size_t expected, uint32_t expected_magic, int *fds, int max) {
    struct iovec part = {buf, expected};
    char control[CMSG_SPACE(sizeof(int) * MAX_IMAGES)];
    struct msghdr header = {.msg_iov = &part, .msg_iovlen = 1, .msg_control = control, .msg_controllen = sizeof control};
    ssize_t n;
    do {
        n = recvmsg(socket_fd, &header, MSG_CMSG_CLOEXEC);
    } while (n < 0 && errno == EINTR);
    uint32_t magic = 0;
    if (n >= (ssize_t) sizeof magic) memcpy(&magic, buf, sizeof magic);
    int valid = n == (ssize_t) expected && magic == expected_magic;
    int count = 0;
    for (struct cmsghdr *c = n > 0 ? CMSG_FIRSTHDR(&header) : NULL; c; c = CMSG_NXTHDR(&header, c)) {
        if (c->cmsg_level != SOL_SOCKET || c->cmsg_type != SCM_RIGHTS) continue;
        int received = (int) ((c->cmsg_len - CMSG_LEN(0)) / sizeof(int));
        for (int i = 0; i < received; i++) {
            int fd;
            memcpy(&fd, CMSG_DATA(c) + i * sizeof(int), sizeof fd);
            if (valid && count < max) fds[count++] = fd;
            else close(fd);
        }
    }
    return valid ? count : -1;
}

static int receive_message(int socket_fd, struct message *m, int *fds, int max) {
    return receive_bytes(socket_fd, m, sizeof *m, WSI_MAGIC, fds, max);
}

static int connect_launcher(void) {
    const char *runtime = getenv("XDG_RUNTIME_DIR");
    if (!runtime) return -1;
    struct sockaddr_un address = {.sun_family = AF_UNIX};
    if (strlen(runtime) + sizeof "/omalauncher-wsi" > sizeof address.sun_path) return -1;
    strcpy(address.sun_path, runtime);
    strcat(address.sun_path, "/omalauncher-wsi");
    int fd = socket(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, 0);
    if (fd < 0) return -1;
    if (connect(fd, (struct sockaddr *) &address, sizeof address) != 0) {
        close(fd);
        return -1;
    }
    return fd;
}

static uint32_t launcher_shows(void) {
    int fd = connect_launcher();
    if (fd < 0) return 0;
    struct message answer = {0};
    struct pollfd in = {fd, POLLIN, 0};
    int answered = send_message(fd, (struct message) {.magic = WSI_MAGIC, .op = OP_QUERY}, -1) && poll(&in, 1, QUERY_WAIT_MS) > 0 &&
                   receive_message(fd, &answer, NULL, 0) >= 0 && answer.op == OP_QUERY;
    close(fd);
    return answered ? answer.a : 0;
}

static int is_rgba(VkFormat format) { return format == VK_FORMAT_R8G8B8A8_UNORM || format == VK_FORMAT_R8G8B8A8_SRGB; }

static int is_bgra(VkFormat format) { return format == VK_FORMAT_B8G8R8A8_UNORM || format == VK_FORMAT_B8G8R8A8_SRGB; }

static int shown_as_is(VkColorSpaceKHR space) {
    return space == VK_COLOR_SPACE_SRGB_NONLINEAR_KHR || space == VK_COLOR_SPACE_PASS_THROUGH_EXT;
}

struct format_list {
    VkSurfaceFormatKHR formats[64 + 4];
    uint32_t count;
};

static void add_format(struct format_list *list, VkFormat format, VkColorSpaceKHR space) {
    list->formats[list->count++] = (VkSurfaceFormatKHR) {format, space};
}

static VkResult list_formats(struct instance *in, VkPhysicalDevice physical, const struct surface *surface, struct format_list *list) {
    VkSurfaceFormatKHR all[64];
    uint32_t n = 64;
    VkResult result = in->GetPhysicalDeviceSurfaceFormatsKHR(physical, surface->handle, &n, all);
    if (result != VK_SUCCESS && result != VK_INCOMPLETE) return result;
    for (uint32_t i = 0; i < n; i++) {
        if (is_rgba(all[i].format) && shown_as_is(all[i].colorSpace)) add_format(list, all[i].format, all[i].colorSpace);
    }
    if (list->count == 0 && surface->xid != 0) {
        add_format(list, VK_FORMAT_R8G8B8A8_UNORM, VK_COLOR_SPACE_SRGB_NONLINEAR_KHR);
        add_format(list, VK_FORMAT_R8G8B8A8_SRGB, VK_COLOR_SPACE_SRGB_NONLINEAR_KHR);
    }
    uint32_t shows = launcher_shows();
    if (shows & WSI_SHOWS_TEN_BITS) add_format(list, TEN_BITS, VK_COLOR_SPACE_SRGB_NONLINEAR_KHR);
    if (shows & WSI_SHOWS_HDR10 && in->names_colour_spaces) add_format(list, TEN_BITS, VK_COLOR_SPACE_HDR10_ST2084_EXT);
    if (shows & WSI_SHOWS_SCRGB && in->names_colour_spaces) add_format(list, HALF_FLOATS, SCRGB);
    return VK_SUCCESS;
}

static VKAPI_ATTR VkResult VKAPI_CALL surface_formats(VkPhysicalDevice physical, VkSurfaceKHR surface, uint32_t *count,
                                                      VkSurfaceFormatKHR *formats) {
    struct instance *in = instance_of(physical);
    struct surface *slot = surface_of(surface);
    if (!slot || !supported(in, physical)) return in->GetPhysicalDeviceSurfaceFormatsKHR(physical, surface, count, formats);
    struct format_list list = {.count = 0};
    VkResult result = list_formats(in, physical, slot, &list);
    if (result != VK_SUCCESS) return result;
    uint32_t given = formats && *count < list.count ? *count : list.count;
    if (formats) memcpy(formats, list.formats, given * sizeof *formats);
    *count = given;
    return given < list.count ? VK_INCOMPLETE : VK_SUCCESS;
}

static VKAPI_ATTR VkResult VKAPI_CALL surface_formats2(VkPhysicalDevice physical, const VkPhysicalDeviceSurfaceInfo2KHR *info,
                                                       uint32_t *count, VkSurfaceFormat2KHR *formats) {
    struct instance *in = instance_of(physical);
    if (!surface_of(info->surface) || !supported(in, physical)) {
        return in->GetPhysicalDeviceSurfaceFormats2KHR(physical, info, count, formats);
    }
    VkSurfaceFormatKHR plain[64 + 4];
    uint32_t n = 64 + 4;
    VkResult result = surface_formats(physical, info->surface, &n, plain);
    if (result != VK_SUCCESS) return result;
    if (!formats) {
        *count = n;
        return VK_SUCCESS;
    }
    uint32_t i = 0;
    for (; i < n && i < *count; i++) formats[i].surfaceFormat = plain[i];
    *count = i;
    return i < n ? VK_INCOMPLETE : VK_SUCCESS;
}

static void free_swapchain(struct device *d, VkDevice device, struct swapchain *s) {
    for (uint32_t i = 0; i < s->count; i++) {
        struct image *image = &s->images[i];
        if (image->fence) d->DestroyFence(device, image->fence, NULL);
        if (image->image) d->DestroyImage(device, image->image, NULL);
        if (image->memory) d->FreeMemory(device, image->memory, NULL);
        if (image->release_fd >= 0) close(image->release_fd);
    }
    if (s->socket >= 0) close(s->socket);
    pthread_cond_destroy(&s->changed);
    pthread_mutex_destroy(&s->lock);
    free(s);
}

static VkResult import_image(struct device *d, VkDevice device, const VkSwapchainCreateInfoKHR *info, struct image *image, int fd,
                             const struct create_response *resp) {
    VkSubresourceLayout planes[MAX_PLANES] = {0};
    uint32_t plane_count = resp->plane_count > 0 && resp->plane_count <= MAX_PLANES ? resp->plane_count : 1;
    for (uint32_t p = 0; p < plane_count; p++) {
        planes[p].offset = resp->offsets[p];
        planes[p].rowPitch = resp->pitches[p];
    }
    VkImageDrmFormatModifierExplicitCreateInfoEXT modifier = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_DRM_FORMAT_MODIFIER_EXPLICIT_CREATE_INFO_EXT,
        .drmFormatModifier = resp->modifier,
        .drmFormatModifierPlaneCount = plane_count,
        .pPlaneLayouts = planes,
    };
    VkExternalMemoryImageCreateInfo external = {
        .sType = VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_IMAGE_CREATE_INFO,
        .pNext = &modifier,
        .handleTypes = VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT,
    };
    VkImageFormatListCreateInfo list;
    VkImageCreateInfo create = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO,
        .pNext = &external,
        .imageType = VK_IMAGE_TYPE_2D,
        .format = info->imageFormat,
        .extent = {info->imageExtent.width, info->imageExtent.height, 1},
        .mipLevels = 1,
        .arrayLayers = info->imageArrayLayers,
        .samples = VK_SAMPLE_COUNT_1_BIT,
        .tiling = VK_IMAGE_TILING_DRM_FORMAT_MODIFIER_EXT,
        .usage = info->imageUsage,
        .sharingMode = info->imageSharingMode,
        .queueFamilyIndexCount = info->queueFamilyIndexCount,
        .pQueueFamilyIndices = info->pQueueFamilyIndices,
    };
    if (info->flags & VK_SWAPCHAIN_CREATE_MUTABLE_FORMAT_BIT_KHR) {
        for (const VkBaseInStructure *p = info->pNext; p; p = p->pNext) {
            if (p->sType != VK_STRUCTURE_TYPE_IMAGE_FORMAT_LIST_CREATE_INFO) continue;
            list = *(const VkImageFormatListCreateInfo *) p;
            list.pNext = create.pNext;
            create.pNext = &list;
            create.flags |= VK_IMAGE_CREATE_MUTABLE_FORMAT_BIT;
        }
    }
    VkResult result = d->CreateImage(device, &create, NULL, &image->image);
    if (result != VK_SUCCESS) return result;

    VkMemoryRequirements needs;
    d->GetImageMemoryRequirements(device, image->image, &needs);
    VkMemoryFdPropertiesKHR properties = {.sType = VK_STRUCTURE_TYPE_MEMORY_FD_PROPERTIES_KHR};
    result = d->GetMemoryFdPropertiesKHR(device, VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT, fd, &properties);
    uint32_t types = needs.memoryTypeBits & properties.memoryTypeBits;
    if (result != VK_SUCCESS || !types) return VK_ERROR_INITIALIZATION_FAILED;

    VkMemoryDedicatedAllocateInfo dedicated = {.sType = VK_STRUCTURE_TYPE_MEMORY_DEDICATED_ALLOCATE_INFO, .image = image->image};
    int copy = dup(fd);
    VkImportMemoryFdInfoKHR import = {
        .sType = VK_STRUCTURE_TYPE_IMPORT_MEMORY_FD_INFO_KHR,
        .pNext = &dedicated,
        .handleType = VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT,
        .fd = copy,
    };
    VkMemoryAllocateInfo allocate = {
        .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,
        .pNext = &import,
        .allocationSize = needs.size,
        .memoryTypeIndex = (uint32_t) __builtin_ctz(types),
    };
    panvk_import_begin_shared();
    result = d->AllocateMemory(device, &allocate, NULL, &image->memory);
    panvk_import_end_shared();
    if (result != VK_SUCCESS) {
        close(copy);
        return result;
    }
    result = d->BindImageMemory(device, image->image, image->memory, 0);
    if (result != VK_SUCCESS) return result;

    VkExportFenceCreateInfo exported = {
        .sType = VK_STRUCTURE_TYPE_EXPORT_FENCE_CREATE_INFO,
        .handleTypes = VK_EXTERNAL_FENCE_HANDLE_TYPE_SYNC_FD_BIT,
    };
    VkFenceCreateInfo fence = {.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO, .pNext = &exported};
    return d->CreateFence(device, &fence, NULL, &image->fence);
}

static VKAPI_ATTR VkResult VKAPI_CALL allocate_memory(VkDevice device, const VkMemoryAllocateInfo *info,
                                                      const VkAllocationCallbacks *allocator, VkDeviceMemory *memory) {
    panvk_import_begin_own();
    VkResult result = device_of(device)->AllocateMemory(device, info, allocator, memory);
    panvk_import_end_own();
    return result;
}

static uint32_t collect_modifiers(struct device *d, const VkSwapchainCreateInfoKHR *info, uint64_t out[MAX_MODIFIERS]) {
    struct instance *in = instance_of(d->physical);
    if (!in || !in->GetPhysicalDeviceFormatProperties2) return 0;
    VkDrmFormatModifierPropertiesListEXT list = {.sType = VK_STRUCTURE_TYPE_DRM_FORMAT_MODIFIER_PROPERTIES_LIST_EXT};
    VkFormatProperties2 props2 = {.sType = VK_STRUCTURE_TYPE_FORMAT_PROPERTIES_2, .pNext = &list};
    in->GetPhysicalDeviceFormatProperties2(d->physical, info->imageFormat, &props2);
    if (list.drmFormatModifierCount == 0) return 0;
    VkDrmFormatModifierPropertiesEXT *all = calloc(list.drmFormatModifierCount, sizeof *all);
    if (!all) return 0;
    list.pDrmFormatModifierProperties = all;
    in->GetPhysicalDeviceFormatProperties2(d->physical, info->imageFormat, &props2);
    VkFormatFeatureFlags wanted = VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT;
    if (info->imageUsage & VK_IMAGE_USAGE_SAMPLED_BIT) wanted |= VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT;
    if (info->imageUsage & VK_IMAGE_USAGE_STORAGE_BIT) wanted |= VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT;
    uint32_t kept = 0;
    for (uint32_t i = 0; i < list.drmFormatModifierCount && kept < MAX_MODIFIERS; i++) {
        if (all[i].drmFormatModifier == 0) continue;
        if (all[i].drmFormatModifierPlaneCount == 0 || all[i].drmFormatModifierPlaneCount > MAX_PLANES) continue;
        if ((all[i].drmFormatModifierTilingFeatures & wanted) != wanted) continue;
        out[kept++] = all[i].drmFormatModifier;
    }
    free(all);
    return kept;
}

static VkResult open_swapchain(struct device *d, VkDevice device, const VkSwapchainCreateInfoKHR *info, const struct surface *surface,
                               struct swapchain **out) {
    struct swapchain *s = calloc(1, sizeof *s);
    if (!s) return VK_ERROR_OUT_OF_HOST_MEMORY;
    pthread_mutex_init(&s->lock, NULL);
    pthread_condattr_t clock;
    pthread_condattr_init(&clock);
    pthread_condattr_setclock(&clock, CLOCK_MONOTONIC);
    pthread_cond_init(&s->changed, &clock);
    pthread_condattr_destroy(&clock);
    for (int i = 0; i < MAX_IMAGES; i++) s->images[i].release_fd = -1;
    s->display = surface->display;
    s->surface = surface->surface;
    s->mailbox = info->presentMode == VK_PRESENT_MODE_MAILBOX_KHR || info->presentMode == VK_PRESENT_MODE_IMMEDIATE_KHR;
    s->socket = connect_launcher();
    int fds[MAX_IMAGES];
    int received = 0;
    struct create_response reply = {0};
    if (s->display) wl_display_flush(s->display);
    struct create_request create = {
        .magic = WSI_MAGIC,
        .op = OP_CREATE_V2,
        .target_id = surface->xid ? surface->xid : wl_proxy_get_id((struct wl_proxy *) s->surface),
        .width = info->imageExtent.width,
        .height = info->imageExtent.height,
        .count = MAX_IMAGES,
        .flags = (s->mailbox ? WSI_FLAG_MAILBOX : 0) | (surface->xid ? WSI_FLAG_X11 : 0),
        .vk_format = (uint32_t) info->imageFormat,
        .colour_space = (uint32_t) info->imageColorSpace,
    };
    create.modifier_count = collect_modifiers(d, info, create.modifiers);
    if (s->socket >= 0 && send_bytes(s->socket, &create, sizeof create, -1)) {
        received = receive_bytes(s->socket, &reply, sizeof reply, WSI_MAGIC, fds, MAX_IMAGES);
    }
    VkResult result = received > 0 && reply.op == OP_CREATE_V2 && (uint32_t) received == reply.count ? VK_SUCCESS : VK_ERROR_INITIALIZATION_FAILED;
    s->count = result == VK_SUCCESS ? (uint32_t) received : 0;
    s->tells_shown = (reply.flags & 1u) != 0;
    for (uint32_t i = 0; i < s->count && result == VK_SUCCESS; i++) {
        result = import_image(d, device, info, &s->images[i], fds[i], &reply);
    }
    for (int i = 0; i < received; i++) close(fds[i]);
    if (result != VK_SUCCESS) {
        free_swapchain(d, device, s);
        return result;
    }
    *out = s;
    return VK_SUCCESS;
}

static int takes(const VkSwapchainCreateInfoKHR *info) {
    if (is_rgba(info->imageFormat) || is_bgra(info->imageFormat)) return 1;
    if (info->imageFormat == TEN_BITS) return (launcher_shows() & WSI_SHOWS_TEN_BITS) != 0;
    return info->imageFormat == HALF_FLOATS && info->imageColorSpace == SCRGB && launcher_shows() & WSI_SHOWS_SCRGB;
}

static const char *refused(struct device *d, const VkSwapchainCreateInfoKHR *info) {
    static __thread char reason[VK_MAX_EXTENSION_NAME_SIZE + 32];
    if (!takes(info)) {
        snprintf(reason, sizeof reason, "image format %d", info->imageFormat);
        return reason;
    }
    if (info->flags & SWAPCHAIN_PRESENT_TIMING_BIT) return "present timing";
    if (d->ours) return NULL;
    struct instance *in = instance_of(d->physical);
    const char *absent = in ? missing(in, d->physical) : NULL;
    snprintf(reason, sizeof reason, "the driver lacks %s", absent ? absent : VK_KHR_SWAPCHAIN_EXTENSION_NAME);
    return reason;
}

static VKAPI_ATTR VkResult VKAPI_CALL create_swapchain(VkDevice device, const VkSwapchainCreateInfoKHR *info,
                                                       const VkAllocationCallbacks *allocator, VkSwapchainKHR *swapchain) {
    struct device *d = device_of(device);
    struct surface *surface = surface_of(info->surface);
    VkSwapchainCreateInfoKHR changed = *info;
    if (ours(info->oldSwapchain)) changed.oldSwapchain = VK_NULL_HANDLE;
    if (surface) {
        struct swapchain *s;
        const char *refusal = refused(d, info);
        VkResult result = refusal ? VK_ERROR_INITIALIZATION_FAILED : open_swapchain(d, device, info, surface, &s);
        if (result == VK_SUCCESS) {
            pthread_mutex_lock(&lock);
            s->next = swapchains;
            swapchains = s;
            pthread_mutex_unlock(&lock);
            *swapchain = (VkSwapchainKHR) (uintptr_t) s;
            return VK_SUCCESS;
        }
        if (!refusal) refusal = "the launcher gave no images it can use";
        fprintf(stderr, "omalauncher: %ux%u swapchain, present mode %d, without the launcher's vsync: %s\n", info->imageExtent.width,
                info->imageExtent.height, info->presentMode, refusal);
    }
    return d->CreateSwapchainKHR(device, &changed, allocator, swapchain);
}

static VKAPI_ATTR void VKAPI_CALL destroy_swapchain(VkDevice device, VkSwapchainKHR swapchain, const VkAllocationCallbacks *allocator) {
    struct device *d = device_of(device);
    struct swapchain *s = ours(swapchain);
    if (!s) {
        d->DestroySwapchainKHR(device, swapchain, allocator);
        return;
    }
    pthread_mutex_lock(&lock);
    struct swapchain **at = &swapchains;
    while (*at != s) at = &(*at)->next;
    *at = s->next;
    pthread_mutex_unlock(&lock);
    free_swapchain(d, device, s);
}

static VKAPI_ATTR VkResult VKAPI_CALL swapchain_images(VkDevice device, VkSwapchainKHR swapchain, uint32_t *count, VkImage *images) {
    struct swapchain *s = ours(swapchain);
    if (!s) return device_of(device)->GetSwapchainImagesKHR(device, swapchain, count, images);
    if (!images) {
        *count = s->count;
        return VK_SUCCESS;
    }
    uint32_t i = 0;
    for (; i < s->count && i < *count; i++) images[i] = s->images[i].image;
    *count = i;
    return i < s->count ? VK_INCOMPLETE : VK_SUCCESS;
}

static uint64_t now_ns(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (uint64_t) t.tv_sec * 1000000000ull + (uint64_t) t.tv_nsec;
}

static void handle(struct swapchain *s, const struct message *m, int fd) {
    if (m->op == OP_RELEASE && m->a < s->count) {
        struct image *image = &s->images[m->a];
        if (image->release_fd >= 0) close(image->release_fd);
        image->release_fd = fd;
        image->busy = 0;
        return;
    }
    if (m->op == OP_SHOWN) {
        uint64_t id = (uint64_t) m->b << 32 | m->a;
        if (id > s->shown_id) s->shown_id = id;
    }
    if (fd >= 0) close(fd);
}

static VkResult next_message(struct swapchain *s, uint64_t deadline) {
    if (s->closed) return VK_ERROR_OUT_OF_DATE_KHR;
    uint64_t now = now_ns();
    if (s->reading) {
        if (deadline == UINT64_MAX) {
            pthread_cond_wait(&s->changed, &s->lock);
            return VK_SUCCESS;
        }
        struct timespec until = {(time_t) (deadline / 1000000000ull), (long) (deadline % 1000000000ull)};
        return pthread_cond_timedwait(&s->changed, &s->lock, &until) == ETIMEDOUT ? VK_TIMEOUT : VK_SUCCESS;
    }
    int wait = -1;
    if (deadline != UINT64_MAX) {
        uint64_t left = deadline > now ? (deadline - now + 999999) / 1000000 : 0;
        wait = left > INT32_MAX ? INT32_MAX : (int) left;
    }
    s->reading = 1;
    pthread_mutex_unlock(&s->lock);
    struct pollfd in = {s->socket, POLLIN, 0};
    int ready = poll(&in, 1, wait);
    int interrupted = ready < 0 && errno == EINTR;
    struct message m;
    int fd = -1;
    int got = ready > 0 ? receive_message(s->socket, &m, &fd, 1) : -1;
    pthread_mutex_lock(&s->lock);
    s->reading = 0;
    if (got >= 0) handle(s, &m, fd);
    else if (ready != 0 && !interrupted) s->closed = 1;
    pthread_cond_broadcast(&s->changed);
    if (s->closed) return VK_ERROR_OUT_OF_DATE_KHR;
    return ready == 0 ? VK_TIMEOUT : VK_SUCCESS;
}

static uint64_t deadline_after(uint64_t timeout) {
    uint64_t now = now_ns();
    return timeout > UINT64_MAX - now ? UINT64_MAX : now + timeout;
}

static int ready_now(int fence) {
    struct pollfd done = {fence, POLLIN, 0};
    return fence < 0 || poll(&done, 1, 0) > 0;
}

static uint32_t free_image(const struct swapchain *s) {
    uint32_t waiting = s->count;
    for (uint32_t i = 0; i < s->count; i++) {
        if (s->images[i].busy) continue;
        if (ready_now(s->images[i].release_fd)) return i;
        if (waiting == s->count) waiting = i;
    }
    return waiting;
}

static VkResult acquire(struct device *d, VkDevice device, struct swapchain *s, uint64_t timeout, VkSemaphore semaphore, VkFence fence,
                        uint32_t *index) {
    uint64_t deadline = deadline_after(timeout);
    int release_fd = -1;
    pthread_mutex_lock(&s->lock);
    for (;;) {
        uint32_t i = free_image(s);
        if (i < s->count) {
            s->images[i].busy = 1;
            release_fd = s->images[i].release_fd;
            s->images[i].release_fd = -1;
            *index = i;
            break;
        }
        VkResult waited = next_message(s, deadline);
        if (waited != VK_SUCCESS) {
            pthread_mutex_unlock(&s->lock);
            return waited == VK_TIMEOUT && !timeout ? VK_NOT_READY : waited;
        }
    }
    pthread_mutex_unlock(&s->lock);
    if (release_fd >= 0) {
        struct pollfd done = {release_fd, POLLIN, 0};
        while (poll(&done, 1, -1) < 0 && errno == EINTR) {
        }
        close(release_fd);
    }
    VkResult result = VK_SUCCESS;
    if (semaphore) {
        VkImportSemaphoreFdInfoKHR import = {
            .sType = VK_STRUCTURE_TYPE_IMPORT_SEMAPHORE_FD_INFO_KHR,
            .semaphore = semaphore,
            .flags = VK_SEMAPHORE_IMPORT_TEMPORARY_BIT,
            .handleType = VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT,
            .fd = -1,
        };
        result = d->ImportSemaphoreFdKHR(device, &import);
    }
    if (fence && result == VK_SUCCESS) {
        VkImportFenceFdInfoKHR import = {
            .sType = VK_STRUCTURE_TYPE_IMPORT_FENCE_FD_INFO_KHR,
            .fence = fence,
            .flags = VK_FENCE_IMPORT_TEMPORARY_BIT,
            .handleType = VK_EXTERNAL_FENCE_HANDLE_TYPE_SYNC_FD_BIT,
            .fd = -1,
        };
        result = d->ImportFenceFdKHR(device, &import);
    }
    return result;
}

static VKAPI_ATTR VkResult VKAPI_CALL acquire_next_image(VkDevice device, VkSwapchainKHR swapchain, uint64_t timeout,
                                                         VkSemaphore semaphore, VkFence fence, uint32_t *index) {
    struct device *d = device_of(device);
    struct swapchain *s = ours(swapchain);
    if (!s) return d->AcquireNextImageKHR(device, swapchain, timeout, semaphore, fence, index);
    return acquire(d, device, s, timeout, semaphore, fence, index);
}

static VKAPI_ATTR VkResult VKAPI_CALL acquire_next_image2(VkDevice device, const VkAcquireNextImageInfoKHR *info, uint32_t *index) {
    struct device *d = device_of(device);
    struct swapchain *s = ours(info->swapchain);
    if (!s) return d->AcquireNextImage2KHR(device, info, index);
    return acquire(d, device, s, info->timeout, info->semaphore, info->fence, index);
}

static VkResult present_one(struct device *d, VkQueue queue, struct swapchain *s, uint32_t index, uint64_t id,
                            uint32_t wait_count, const VkSemaphore *waits) {
    struct image *image = &s->images[index];
    VkPipelineStageFlags *stages = calloc(wait_count ? wait_count : 1, sizeof *stages);
    if (!stages) return VK_ERROR_OUT_OF_HOST_MEMORY;
    for (uint32_t i = 0; i < wait_count; i++) stages[i] = VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
    VkSubmitInfo submit = {
        .sType = VK_STRUCTURE_TYPE_SUBMIT_INFO,
        .waitSemaphoreCount = wait_count,
        .pWaitSemaphores = waits,
        .pWaitDstStageMask = stages,
    };
    VkResult result = d->QueueSubmit(queue, 1, &submit, image->fence);
    free(stages);
    if (result != VK_SUCCESS) return result;
    VkFenceGetFdInfoKHR get = {
        .sType = VK_STRUCTURE_TYPE_FENCE_GET_FD_INFO_KHR,
        .fence = image->fence,
        .handleType = VK_EXTERNAL_FENCE_HANDLE_TYPE_SYNC_FD_BIT,
    };
    int fd = -1;
    result = d->GetFenceFdKHR(d->handle, &get, &fd);
    if (result != VK_SUCCESS) return result;
    struct message present = {WSI_MAGIC, OP_PRESENT, index, (uint32_t) id, (uint32_t) (id >> 32), 0, 0, 0};
    int sent = send_message(s->socket, present, fd);
    if (fd >= 0) close(fd);
    if (!sent) return VK_ERROR_OUT_OF_DATE_KHR;
    if (s->surface) {
        wl_surface_commit(s->surface);
        wl_display_flush(s->display);
    }
    return VK_SUCCESS;
}

static const void *chained(const void *next, VkStructureType type) {
    const VkBaseInStructure *p = next;
    while (p && p->sType != type) p = p->pNext;
    return p;
}

static uint64_t present_id(const VkPresentInfoKHR *info, uint32_t swapchain) {
    const VkPresentIdKHR *ids = chained(info->pNext, VK_STRUCTURE_TYPE_PRESENT_ID_KHR);
    if (!ids) ids = chained(info->pNext, PRESENT_ID_2);
    return ids && ids->pPresentIds && swapchain < ids->swapchainCount ? ids->pPresentIds[swapchain] : 0;
}

static VKAPI_ATTR VkResult VKAPI_CALL queue_present(VkQueue queue, const VkPresentInfoKHR *info) {
    struct device *d = device_of(queue);
    uint32_t mine = 0;
    for (uint32_t i = 0; i < info->swapchainCount; i++) mine += ours(info->pSwapchains[i]) != NULL;
    if (!mine) return d->QueuePresentKHR(queue, info);
    uint32_t waits = info->waitSemaphoreCount;
    const VkSwapchainPresentFenceInfoEXT *fences = chained(info->pNext, VK_STRUCTURE_TYPE_SWAPCHAIN_PRESENT_FENCE_INFO_EXT);
    VkResult worst = VK_SUCCESS;
    for (uint32_t i = 0; i < info->swapchainCount; i++) {
        struct swapchain *s = ours(info->pSwapchains[i]);
        VkResult result;
        if (s) {
            result = present_one(d, queue, s, info->pImageIndices[i], present_id(info, i), waits, info->pWaitSemaphores);
            if (fences && fences->pFences[i]) d->QueueSubmit(queue, 0, NULL, fences->pFences[i]);
        } else {
            VkSwapchainPresentFenceInfoEXT fence = {.sType = VK_STRUCTURE_TYPE_SWAPCHAIN_PRESENT_FENCE_INFO_EXT, .swapchainCount = 1};
            if (fences) fence.pFences = &fences->pFences[i];
            VkPresentInfoKHR one = {
                .sType = VK_STRUCTURE_TYPE_PRESENT_INFO_KHR,
                .pNext = fences ? &fence : NULL,
                .waitSemaphoreCount = waits,
                .pWaitSemaphores = info->pWaitSemaphores,
                .swapchainCount = 1,
                .pSwapchains = &info->pSwapchains[i],
                .pImageIndices = &info->pImageIndices[i],
            };
            result = d->QueuePresentKHR(queue, &one);
        }
        waits = 0;
        if (info->pResults) info->pResults[i] = result;
        if (result != VK_SUCCESS && (worst == VK_SUCCESS || result < 0)) worst = result;
    }
    return worst;
}

static VkResult wait_shown(struct swapchain *s, uint64_t id, uint64_t timeout) {
    uint64_t deadline = deadline_after(timeout);
    VkResult result = VK_SUCCESS;
    pthread_mutex_lock(&s->lock);
    while (s->tells_shown && s->shown_id < id && result == VK_SUCCESS) result = next_message(s, deadline);
    if (s->shown_id >= id) result = VK_SUCCESS;
    pthread_mutex_unlock(&s->lock);
    return result;
}

static VKAPI_ATTR VkResult VKAPI_CALL wait_for_present(VkDevice device, VkSwapchainKHR swapchain, uint64_t id, uint64_t timeout) {
    struct swapchain *s = ours(swapchain);
    return s ? wait_shown(s, id, timeout) : device_of(device)->WaitForPresentKHR(device, swapchain, id, timeout);
}

static VKAPI_ATTR VkResult VKAPI_CALL wait_for_present2(VkDevice device, VkSwapchainKHR swapchain, const struct present_wait2 *info) {
    struct swapchain *s = ours(swapchain);
    return s ? wait_shown(s, info->id, info->timeout) : device_of(device)->WaitForPresent2(device, swapchain, info);
}

static uint32_t packed(float low, float high, float low_steps, float high_steps) {
    float scaled[2] = {low * low_steps + 0.5f, high * high_steps + 0.5f};
    uint32_t words[2];
    for (int i = 0; i < 2; i++) words[i] = scaled[i] > 0 ? (scaled[i] < UINT16_MAX ? (uint32_t) scaled[i] : UINT16_MAX) : 0;
    return words[0] | words[1] << 16;
}

static uint32_t packed_colour(VkXYColorEXT colour) { return packed(colour.x, colour.y, 50000, 50000); }

static VKAPI_ATTR void VKAPI_CALL set_hdr_metadata(VkDevice device, uint32_t count, const VkSwapchainKHR *handles, const VkHdrMetadataEXT *all) {
    for (uint32_t i = 0; i < count; i++) {
        struct swapchain *s = ours(handles[i]);
        const VkHdrMetadataEXT *m = &all[i];
        if (!s) {
            device_of(device)->SetHdrMetadataEXT(device, 1, &handles[i], m);
            continue;
        }
        struct message message = {
            WSI_MAGIC,
            OP_HDR_METADATA,
            packed_colour(m->displayPrimaryRed),
            packed_colour(m->displayPrimaryGreen),
            packed_colour(m->displayPrimaryBlue),
            packed_colour(m->whitePoint),
            packed(m->maxLuminance, m->minLuminance, 1, 10000),
            packed(m->maxContentLightLevel, m->maxFrameAverageLightLevel, 1, 1),
        };
        send_message(s->socket, message, -1);
    }
}

static VKAPI_ATTR VkResult VKAPI_CALL release_images(VkDevice device, const VkReleaseSwapchainImagesInfoEXT *info) {
    struct swapchain *s = ours(info->swapchain);
    if (!s) return device_of(device)->ReleaseImages(device, info);
    pthread_mutex_lock(&s->lock);
    for (uint32_t i = 0; i < info->imageIndexCount; i++) {
        if (info->pImageIndices[i] < s->count) s->images[info->pImageIndices[i]].busy = 0;
    }
    pthread_mutex_unlock(&s->lock);
    return VK_SUCCESS;
}

static VKAPI_ATTR VkResult VKAPI_CALL swapchain_status(VkDevice device, VkSwapchainKHR swapchain) {
    if (ours(swapchain)) return VK_SUCCESS;
    return device_of(device)->GetSwapchainStatusKHR(device, swapchain);
}

static PFN_vkVoidFunction hook(const char *name) {
    static const struct {
        const char *name;
        PFN_vkVoidFunction function;
    } hooks[] = {
#define HOOK(vulkan, ours) {"vk" #vulkan, (PFN_vkVoidFunction) ours},
        HOOK(CreateInstance, create_instance)
        HOOK(DestroyInstance, destroy_instance)
        HOOK(CreateDevice, create_device)
        HOOK(DestroyDevice, destroy_device)
        HOOK(AllocateMemory, allocate_memory)
        HOOK(CreateWaylandSurfaceKHR, create_wayland_surface)
        HOOK(CreateXlibSurfaceKHR, create_xlib_surface)
        HOOK(CreateXcbSurfaceKHR, create_xcb_surface)
        HOOK(DestroySurfaceKHR, destroy_surface)
        HOOK(GetPhysicalDeviceSurfaceCapabilities2KHR, surface_capabilities2)
        HOOK(GetPhysicalDeviceSurfaceFormatsKHR, surface_formats)
        HOOK(GetPhysicalDeviceSurfaceFormats2KHR, surface_formats2)
        HOOK(CreateSwapchainKHR, create_swapchain)
        HOOK(DestroySwapchainKHR, destroy_swapchain)
        HOOK(GetSwapchainImagesKHR, swapchain_images)
        HOOK(AcquireNextImageKHR, acquire_next_image)
        HOOK(AcquireNextImage2KHR, acquire_next_image2)
        HOOK(QueuePresentKHR, queue_present)
        HOOK(WaitForPresentKHR, wait_for_present)
        HOOK(SetHdrMetadataEXT, set_hdr_metadata)
        HOOK(GetSwapchainStatusKHR, swapchain_status)
        HOOK(WaitForPresent2KHR, wait_for_present2)
        HOOK(ReleaseSwapchainImagesEXT, release_images)
        HOOK(ReleaseSwapchainImagesKHR, release_images)
#undef HOOK
    };
    for (size_t i = 0; i < sizeof hooks / sizeof hooks[0]; i++) {
        if (strcmp(hooks[i].name, name) == 0) return hooks[i].function;
    }
    return NULL;
}

static VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL device_proc(VkDevice device, const char *name) {
    if (strcmp(name, "vkGetDeviceProcAddr") == 0) return (PFN_vkVoidFunction) device_proc;
    struct device *d = device_of(device);
    if (!d) return NULL;
    PFN_vkVoidFunction next = d->next(device, name);
    PFN_vkVoidFunction mine = hook(name);
    return next && mine ? mine : next;
}

static VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL instance_proc(VkInstance instance, const char *name) {
    if (strcmp(name, "vkGetInstanceProcAddr") == 0) return (PFN_vkVoidFunction) instance_proc;
    if (strcmp(name, "vkGetDeviceProcAddr") == 0) return (PFN_vkVoidFunction) device_proc;
    PFN_vkVoidFunction mine = hook(name);
    if (!instance || strcmp(name, "vkCreateInstance") == 0) return mine;
    struct instance *in = instance_of(instance);
    if (!in) return NULL;
    PFN_vkVoidFunction next = in->next(instance, name);
    return next && mine ? mine : next;
}

EXPORT VKAPI_ATTR VkResult VKAPI_CALL vkNegotiateLoaderLayerInterfaceVersion(VkNegotiateLayerInterface *version) {
    if (version->loaderLayerInterfaceVersion > 2) version->loaderLayerInterfaceVersion = 2;
    version->pfnGetInstanceProcAddr = instance_proc;
    version->pfnGetDeviceProcAddr = device_proc;
    version->pfnGetPhysicalDeviceProcAddr = NULL;
    return VK_SUCCESS;
}
