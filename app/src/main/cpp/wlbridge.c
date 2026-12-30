#define VK_USE_PLATFORM_ANDROID_KHR
#define VK_NO_PROTOTYPES
#include <jni.h>
#include <android/data_space.h>
#include <android/hardware_buffer.h>
#include <android/hdr_metadata.h>
#include <android/surface_control.h>
#include <poll.h>
#include <pthread.h>
#include <stdatomic.h>
#include <android/log.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <android/sync.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <setjmp.h>
#include <signal.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/system_properties.h>
#include <sys/un.h>
#include <unistd.h>
#include <vulkan/vulkan.h>

#include "blit.h"
#include "layout.h"

#define TAG "wlbridge"
#define MAX_FDS 28
#define FN(name) Java_dev_omalauncher_wayland_Native_##name


JNIEXPORT jint JNICALL FN(listen)(JNIEnv *env, jclass cls, jstring jpath) {
    const char *path = (*env)->GetStringUTFChars(env, jpath, NULL);
    struct sockaddr_un addr = {.sun_family = AF_UNIX};
    size_t len = strlen(path);
    if (len >= sizeof(addr.sun_path)) {
        (*env)->ReleaseStringUTFChars(env, jpath, path);
        return -ENAMETOOLONG;
    }
    memcpy(addr.sun_path, path, len + 1);
    unlink(path);
    (*env)->ReleaseStringUTFChars(env, jpath, path);

    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (fd < 0) return -errno;
    if (bind(fd, (struct sockaddr *) &addr, sizeof(addr)) < 0 || listen(fd, 16) < 0) {
        int err = errno;
        close(fd);
        return -err;
    }
    return fd;
}

JNIEXPORT jint JNICALL FN(accept)(JNIEnv *env, jclass cls, jint fd) {
    int c;
    do c = accept4(fd, NULL, NULL, SOCK_CLOEXEC); while (c < 0 && errno == EINTR);
    return c < 0 ? -errno : c;
}

// Reads into the direct buffer at [off, capacity) and received fds into
// fds[1..], fds[0] = fd count. Returns bytes read, 0 on EOF, -errno on failure.
JNIEXPORT jint JNICALL FN(recv)(JNIEnv *env, jclass cls, jint fd, jobject jbuf, jint off, jintArray jfds) {
    uint8_t *buf = (*env)->GetDirectBufferAddress(env, jbuf);
    jlong cap = (*env)->GetDirectBufferCapacity(env, jbuf);
    if (!buf || off < 0 || off >= cap) return -ENOBUFS;
    char cbuf[CMSG_SPACE(sizeof(int) * MAX_FDS)];
    struct iovec iov = {.iov_base = buf + off, .iov_len = (size_t) (cap - off)};
    struct msghdr msg = {.msg_iov = &iov, .msg_iovlen = 1, .msg_control = cbuf, .msg_controllen = sizeof(cbuf)};
    ssize_t n;
    do n = recvmsg(fd, &msg, MSG_CMSG_CLOEXEC); while (n < 0 && errno == EINTR);
    if (n < 0) return -errno;

    jint fds[MAX_FDS + 1];
    int count = 0;
    for (struct cmsghdr *c = CMSG_FIRSTHDR(&msg); c; c = CMSG_NXTHDR(&msg, c)) {
        if (c->cmsg_level != SOL_SOCKET || c->cmsg_type != SCM_RIGHTS) continue;
        int nfd = (int) ((c->cmsg_len - CMSG_LEN(0)) / sizeof(int));
        int *p = (int *) CMSG_DATA(c);
        for (int i = 0; i < nfd; i++) {
            if (count < MAX_FDS) fds[1 + count++] = p[i];
            else close(p[i]);
        }
    }
    fds[0] = count;
    (*env)->SetIntArrayRegion(env, jfds, 0, count + 1, fds);
    return (jint) n;
}

// Sends len bytes of the direct buffer, attaching fds[0..nfds) to the first
// chunk. Returns bytes sent or -errno.
JNIEXPORT jint JNICALL FN(send)(JNIEnv *env, jclass cls, jint fd, jobject jbuf, jint len, jintArray jfds, jint nfds) {
    uint8_t *buf = (*env)->GetDirectBufferAddress(env, jbuf);
    if (!buf) return -EINVAL;
    int fds[MAX_FDS];
    if (nfds > MAX_FDS) return -EINVAL;
    if (nfds > 0) (*env)->GetIntArrayRegion(env, jfds, 0, nfds, fds);
    int sent = 0;
    while (sent < len) {
        struct iovec iov = {.iov_base = buf + sent, .iov_len = (size_t) (len - sent)};
        struct msghdr msg = {.msg_iov = &iov, .msg_iovlen = 1};
        char cbuf[CMSG_SPACE(sizeof(int) * MAX_FDS)];
        if (nfds > 0 && sent == 0) {
            msg.msg_control = cbuf;
            msg.msg_controllen = CMSG_SPACE(sizeof(int) * nfds);
            struct cmsghdr *c = CMSG_FIRSTHDR(&msg);
            c->cmsg_level = SOL_SOCKET;
            c->cmsg_type = SCM_RIGHTS;
            c->cmsg_len = CMSG_LEN(sizeof(int) * nfds);
            memcpy(CMSG_DATA(c), fds, sizeof(int) * nfds);
        }
        ssize_t n = sendmsg(fd, &msg, MSG_NOSIGNAL);
        if (n < 0) {
            if (errno == EINTR) continue;
            return -errno;
        }
        sent += (int) n;
    }
    return sent;
}

JNIEXPORT void JNICALL FN(close)(JNIEnv *env, jclass cls, jint fd) {
    close(fd);
}

JNIEXPORT void JNICALL FN(shutdown)(JNIEnv *env, jclass cls, jint fd) {
    shutdown(fd, SHUT_RDWR);
}

JNIEXPORT jint JNICALL FN(openReadOnly)(JNIEnv *env, jclass cls, jstring jpath) {
    const char *path = (*env)->GetStringUTFChars(env, jpath, NULL);
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    (*env)->ReleaseStringUTFChars(env, jpath, path);
    return fd < 0 ? -errno : fd;
}

JNIEXPORT jlong JNICALL FN(mmap)(JNIEnv *env, jclass cls, jint fd, jint size) {
    if (size <= 0) return 0;
    void *p = mmap(NULL, (size_t) size, PROT_READ, MAP_SHARED, fd, 0);
    return p == MAP_FAILED ? 0 : (jlong) (intptr_t) p;
}

JNIEXPORT void JNICALL FN(munmap)(JNIEnv *env, jclass cls, jlong ptr, jint size) {
    if (ptr) munmap((void *) (intptr_t) ptr, (size_t) size);
}

// A client may shrink its pool file under us: reads catch SIGBUS.
static __thread sigjmp_buf *bus_jmp;
static struct sigaction old_bus;

static void on_sigbus(int sig, siginfo_t *info, void *ctx) {
    if (bus_jmp) siglongjmp(*bus_jmp, 1);
    sigaction(SIGBUS, &old_bus, NULL);
    raise(SIGBUS);
}

JNIEXPORT void JNICALL FN(installSigbusGuard)(JNIEnv *env, jclass cls) {
    struct sigaction sa = {.sa_sigaction = on_sigbus, .sa_flags = SA_SIGINFO | SA_ONSTACK};
    sigaction(SIGBUS, &sa, &old_bus);
}

// RGBA with premultiplied alpha. Callers serialize access per store.
JNIEXPORT jlong JNICALL FN(storeAlloc)(JNIEnv *env, jclass cls, jint width, jint height) {
    if (width <= 0 || height <= 0 || width > 16384 || height > 16384) return 0;
    Store *s = calloc(1, sizeof(Store) + (size_t) width * height * 4);
    if (!s) return 0;
    s->width = width;
    s->height = height;
    s->translucent = 1;
    return (jlong) (intptr_t) s;
}

JNIEXPORT void JNICALL FN(storeFree)(JNIEnv *env, jclass cls, jlong ptr) {
    free((void *) (intptr_t) ptr);
}

JNIEXPORT jboolean JNICALL FN(storeRead)(JNIEnv *env, jclass cls, jlong ptr, jintArray out) {
    const Store *s = (const Store *) (intptr_t) ptr;
    jsize count = s->width * s->height;
    if ((*env)->GetArrayLength(env, out) != count) return JNI_FALSE;
    (*env)->SetIntArrayRegion(env, out, 0, count, (const jint *) s->px);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL FN(storeFill)(JNIEnv *env, jclass cls, jlong ptr, jint abgr) {
    Store *s = (Store *) (intptr_t) ptr;
    for (int i = 0; i < s->width * s->height; i++) s->px[i] = (uint32_t) abgr;
    s->translucent = (uint32_t) abgr < 0xff000000u;
}

enum { SHM_ARGB8888 = 0, SHM_XRGB8888 = 1, SHM_ABGR8888 = 0x34324241, SHM_XBGR8888 = 0x34324258 };

static inline uint32_t copy_row(uint32_t *restrict d, const uint32_t *restrict s, int n, int format) {
    uint32_t all = 0xff000000u;
    switch (format) {
        case SHM_XRGB8888:
            for (int x = 0; x < n; x++) d[x] = swizzled(s[x]) | 0xff000000u;
            break;
        case SHM_XBGR8888:
            for (int x = 0; x < n; x++) d[x] = s[x] | 0xff000000u;
            break;
        case SHM_ABGR8888:
            for (int x = 0; x < n; x++) {
                uint32_t p = s[x];
                all &= p;
                d[x] = p;
            }
            break;
        default:
            for (int x = 0; x < n; x++) {
                uint32_t p = s[x];
                all &= p;
                d[x] = swizzled(p);
            }
    }
    return all & 0xff000000u;
}

// Copies the given rects (x, y, w, h in buffer pixels) of a shm buffer into
// the store, which has the buffer's size. Returns 0, or -1 on SIGBUS.
JNIEXPORT jint JNICALL FN(storeCopy)(JNIEnv *env, jclass cls, jlong shm, jint offset, jint stride, jint format,
                                     jlong store, jintArray jrects, jint count) {
    Store *st = (Store *) (intptr_t) store;
    jint *rects = (*env)->GetIntArrayElements(env, jrects, NULL);
    const uint8_t *src = (const uint8_t *) (intptr_t) shm + offset;
    sigjmp_buf jmp;
    int result = 0;
    if (sigsetjmp(jmp, 1) == 0) {
        bus_jmp = &jmp;
        for (int i = 0; i < count; i++) {
            int x0 = max_i(rects[i * 4], 0), y0 = max_i(rects[i * 4 + 1], 0);
            int x1 = min_i(rects[i * 4] + rects[i * 4 + 2], st->width);
            int y1 = min_i(rects[i * 4 + 1] + rects[i * 4 + 3], st->height);
            uint32_t all = 0xff000000u;
            for (int y = y0; y < y1; y++) {
                const uint32_t *s = (const uint32_t *) (src + (size_t) y * stride) + x0;
                all &= copy_row(st->px + (size_t) y * st->width + x0, s, x1 - x0, format);
            }
            if (all != 0xff000000u) {
                st->translucent = 1;
            } else if (x0 == 0 && y0 == 0 && x1 == st->width && y1 == st->height) {
                st->translucent = 0;
            }
        }
    } else {
        __android_log_print(ANDROID_LOG_WARN, TAG, "SIGBUS reading client buffer");
        result = -1;
    }
    bus_jmp = NULL;
    (*env)->ReleaseIntArrayElements(env, jrects, rects, JNI_ABORT);
    return result;
}

#define WSI_MAGIC 0x49535741u
#define WSI_IMAGES 8
#define WSI_MAX_MODIFIERS 16
#define WSI_MAX_PLANES 4
enum { WSI_CREATE = 1, WSI_PRESENT = 2, WSI_RELEASE = 3, WSI_SHOWN = 4, WSI_CREATE_V2 = 5, WSI_QUERY = 6, WSI_HDR_METADATA = 7 };
#define WSI_TELLS_SHOWN 1u
#define HDR_METADATA_WORDS 6
#define LEAST_HDR_RATIO 1.02f
#define LUT_ONE_DIMENSION 1
#define LUT_KEY_MAX_RGB 1
enum { HAL_PIXEL_FORMAT_BGRA_8888 = 5 };

typedef struct {
    uint32_t magic, op, a, b, c, d, e, f;
} WsiMessage;

typedef struct {
    uint32_t magic, op, target_id, width, height, count, flags, vk_format, modifier_count, colour_space;
    uint64_t modifiers[WSI_MAX_MODIFIERS];
} WsiCreateReq;

typedef struct {
    uint32_t magic, op, count, flags, plane_count, linear;
    uint64_t modifier;
    uint32_t offsets[WSI_MAX_PLANES];
    uint32_t pitches[WSI_MAX_PLANES];
} WsiCreateResp;

typedef struct {
    atomic_int refs;
    int socket;
    int count, width, height;
    int linear;
    PixelLayout layout;
    atomic_int has_metadata;
    _Atomic uint32_t metadata[HDR_METADATA_WORDS];
    uint64_t modifier;
    AHardwareBuffer *buffers[WSI_IMAGES];
} Swapchain;

static void swapchain_unref(Swapchain *s) {
    if (!s || atomic_fetch_sub(&s->refs, 1) != 1) return;
    for (int i = 0; i < s->count; i++) AHardwareBuffer_release(s->buffers[i]);
    close(s->socket);
    free(s);
}

static void wsi_send_bytes(int fd, const void *bytes, size_t size, const int *fds, int count) {
    struct iovec part = {(void *) bytes, size};
    char control[CMSG_SPACE(sizeof(int) * WSI_IMAGES)] = {0};
    struct msghdr header = {.msg_iov = &part, .msg_iovlen = 1};
    if (count > 0) {
        header.msg_control = control;
        header.msg_controllen = CMSG_SPACE(sizeof(int) * count);
        struct cmsghdr *c = CMSG_FIRSTHDR(&header);
        c->cmsg_level = SOL_SOCKET;
        c->cmsg_type = SCM_RIGHTS;
        c->cmsg_len = CMSG_LEN(sizeof(int) * count);
        memcpy(CMSG_DATA(c), fds, sizeof(int) * count);
    }
    if (sendmsg(fd, &header, MSG_NOSIGNAL | MSG_DONTWAIT) < 0) __android_log_print(ANDROID_LOG_WARN, TAG, "wsi send: %s", strerror(errno));
}

static void wsi_send(int fd, WsiMessage m, const int *fds, int count) {
    wsi_send_bytes(fd, &m, sizeof m, fds, count);
}

static void swapchain_release(Swapchain *s, int index, int fence) {
    wsi_send(s->socket, (WsiMessage) {WSI_MAGIC, WSI_RELEASE, (uint32_t) index}, &fence, fence >= 0);
    if (fence >= 0) close(fence);
}

static int buffer_dmabuf(AHardwareBuffer *buffer, size_t size) {
    int pair[2];
    if (socketpair(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0, pair) != 0) return -1;
    int result = -1;
    off_t best = 0;
    if (AHardwareBuffer_sendHandleToUnixSocket(buffer, pair[0]) == 0) {
        char data[4096];
        char control[CMSG_SPACE(sizeof(int) * 32)];
        struct iovec part = {data, sizeof data};
        struct msghdr header = {.msg_iov = &part, .msg_iovlen = 1, .msg_control = control, .msg_controllen = sizeof control};
        if (recvmsg(pair[1], &header, MSG_CMSG_CLOEXEC) > 0) {
            for (struct cmsghdr *c = CMSG_FIRSTHDR(&header); c; c = CMSG_NXTHDR(&header, c)) {
                if (c->cmsg_level != SOL_SOCKET || c->cmsg_type != SCM_RIGHTS) continue;
                int count = (int) ((c->cmsg_len - CMSG_LEN(0)) / sizeof(int));
                for (int i = 0; i < count; i++) {
                    int fd;
                    memcpy(&fd, CMSG_DATA(c) + i * sizeof(int), sizeof fd);
                    off_t end = lseek(fd, 0, SEEK_END);
                    if (end >= (off_t) size && (result < 0 || end > best)) {
                        if (result >= 0) close(result);
                        result = fd;
                        best = end;
                    } else {
                        close(fd);
                    }
                }
            }
        }
    }
    close(pair[0]);
    close(pair[1]);
    return result;
}

typedef struct {
    int tried, ok;
    void *lib;
    VkInstance instance;
    VkPhysicalDevice physical;
    VkDevice device;
    PFN_vkGetPhysicalDeviceFormatProperties2 GetPhysicalDeviceFormatProperties2;
    PFN_vkGetAndroidHardwareBufferPropertiesANDROID GetAndroidHardwareBufferPropertiesANDROID;
    PFN_vkCreateImage CreateImage;
    PFN_vkDestroyImage DestroyImage;
    PFN_vkAllocateMemory AllocateMemory;
    PFN_vkFreeMemory FreeMemory;
    PFN_vkBindImageMemory BindImageMemory;
    PFN_vkGetImageDrmFormatModifierPropertiesEXT GetImageDrmFormatModifierPropertiesEXT;
    PFN_vkGetImageSubresourceLayout GetImageSubresourceLayout;
} HostVk;

static HostVk host_vk;
static pthread_mutex_t host_vk_lock = PTHREAD_MUTEX_INITIALIZER;

static int has_ext(const VkExtensionProperties *exts, uint32_t count, const char *name) {
    for (uint32_t i = 0; i < count; i++) {
        if (strcmp(exts[i].extensionName, name) == 0) return 1;
    }
    return 0;
}

static int host_vk_ready(void) {
    if (host_vk.tried) return host_vk.ok;
    host_vk.tried = 1;
    host_vk.lib = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    if (!host_vk.lib) return 0;
    PFN_vkGetInstanceProcAddr gipa = (PFN_vkGetInstanceProcAddr) dlsym(host_vk.lib, "vkGetInstanceProcAddr");
    if (!gipa) return 0;
    PFN_vkCreateInstance create_instance = (PFN_vkCreateInstance) gipa(VK_NULL_HANDLE, "vkCreateInstance");
    if (!create_instance) return 0;
    VkApplicationInfo app = {.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO, .apiVersion = VK_API_VERSION_1_1};
    VkInstanceCreateInfo ici = {.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO, .pApplicationInfo = &app};
    if (create_instance(&ici, NULL, &host_vk.instance) != VK_SUCCESS) return 0;

    PFN_vkEnumeratePhysicalDevices enum_devs = (PFN_vkEnumeratePhysicalDevices) gipa(host_vk.instance, "vkEnumeratePhysicalDevices");
    PFN_vkEnumerateDeviceExtensionProperties enum_exts =
        (PFN_vkEnumerateDeviceExtensionProperties) gipa(host_vk.instance, "vkEnumerateDeviceExtensionProperties");
    PFN_vkCreateDevice create_dev = (PFN_vkCreateDevice) gipa(host_vk.instance, "vkCreateDevice");
    PFN_vkGetDeviceProcAddr gdpa = (PFN_vkGetDeviceProcAddr) gipa(host_vk.instance, "vkGetDeviceProcAddr");
    host_vk.GetPhysicalDeviceFormatProperties2 =
        (PFN_vkGetPhysicalDeviceFormatProperties2) gipa(host_vk.instance, "vkGetPhysicalDeviceFormatProperties2");
    if (!enum_devs || !enum_exts || !create_dev || !gdpa || !host_vk.GetPhysicalDeviceFormatProperties2) return 0;

    VkPhysicalDevice devs[8];
    uint32_t dev_count = 8;
    if (enum_devs(host_vk.instance, &dev_count, devs) < 0 || dev_count == 0) return 0;
    static const char *const req_exts[] = {
        VK_ANDROID_EXTERNAL_MEMORY_ANDROID_HARDWARE_BUFFER_EXTENSION_NAME,
        VK_EXT_IMAGE_DRM_FORMAT_MODIFIER_EXTENSION_NAME,
        VK_EXT_QUEUE_FAMILY_FOREIGN_EXTENSION_NAME,
        VK_KHR_EXTERNAL_MEMORY_EXTENSION_NAME,
        VK_KHR_DEDICATED_ALLOCATION_EXTENSION_NAME,
        VK_KHR_GET_MEMORY_REQUIREMENTS_2_EXTENSION_NAME,
        VK_KHR_BIND_MEMORY_2_EXTENSION_NAME,
        VK_KHR_SAMPLER_YCBCR_CONVERSION_EXTENSION_NAME,
        VK_KHR_IMAGE_FORMAT_LIST_EXTENSION_NAME,
    };
    const uint32_t req_count = (uint32_t) (sizeof req_exts / sizeof req_exts[0]);

    for (uint32_t d = 0; d < dev_count; d++) {
        uint32_t ext_count = 0;
        if (enum_exts(devs[d], NULL, &ext_count, NULL) != VK_SUCCESS || ext_count == 0) continue;
        VkExtensionProperties *exts = calloc(ext_count, sizeof *exts);
        if (!exts) continue;
        int match = enum_exts(devs[d], NULL, &ext_count, exts) == VK_SUCCESS;
        for (uint32_t r = 0; match && r < req_count; r++) match = has_ext(exts, ext_count, req_exts[r]);
        free(exts);
        if (!match) continue;
        float prio = 1.0f;
        VkDeviceQueueCreateInfo qci = {.sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO, .queueCount = 1, .pQueuePriorities = &prio};
        VkDeviceCreateInfo dci = {
            .sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO,
            .queueCreateInfoCount = 1,
            .pQueueCreateInfos = &qci,
            .enabledExtensionCount = req_count,
            .ppEnabledExtensionNames = req_exts,
        };
        if (create_dev(devs[d], &dci, NULL, &host_vk.device) == VK_SUCCESS) {
            host_vk.physical = devs[d];
            break;
        }
    }
    if (!host_vk.device) return 0;
    host_vk.GetAndroidHardwareBufferPropertiesANDROID =
        (PFN_vkGetAndroidHardwareBufferPropertiesANDROID) gdpa(host_vk.device, "vkGetAndroidHardwareBufferPropertiesANDROID");
    host_vk.CreateImage = (PFN_vkCreateImage) gdpa(host_vk.device, "vkCreateImage");
    host_vk.DestroyImage = (PFN_vkDestroyImage) gdpa(host_vk.device, "vkDestroyImage");
    host_vk.AllocateMemory = (PFN_vkAllocateMemory) gdpa(host_vk.device, "vkAllocateMemory");
    host_vk.FreeMemory = (PFN_vkFreeMemory) gdpa(host_vk.device, "vkFreeMemory");
    host_vk.BindImageMemory = (PFN_vkBindImageMemory) gdpa(host_vk.device, "vkBindImageMemory");
    host_vk.GetImageDrmFormatModifierPropertiesEXT =
        (PFN_vkGetImageDrmFormatModifierPropertiesEXT) gdpa(host_vk.device, "vkGetImageDrmFormatModifierPropertiesEXT");
    host_vk.GetImageSubresourceLayout = (PFN_vkGetImageSubresourceLayout) gdpa(host_vk.device, "vkGetImageSubresourceLayout");
    host_vk.ok = host_vk.GetAndroidHardwareBufferPropertiesANDROID && host_vk.CreateImage && host_vk.DestroyImage &&
                 host_vk.AllocateMemory && host_vk.FreeMemory && host_vk.BindImageMemory &&
                 host_vk.GetImageDrmFormatModifierPropertiesEXT && host_vk.GetImageSubresourceLayout;
    return host_vk.ok;
}

static int host_vk_inspect(AHardwareBuffer *ahb, uint32_t width, uint32_t height, VkFormat vk_format,
                           const uint64_t *guest_mods, int guest_count, WsiCreateResp *resp, size_t *alloc_size) {
    if (guest_count <= 0) return 0;
    pthread_mutex_lock(&host_vk_lock);
    if (!host_vk_ready()) {
        pthread_mutex_unlock(&host_vk_lock);
        return 0;
    }
    VkFormat format = vk_format ? vk_format : VK_FORMAT_R8G8B8A8_UNORM;
    VkDrmFormatModifierPropertiesListEXT mod_list = {.sType = VK_STRUCTURE_TYPE_DRM_FORMAT_MODIFIER_PROPERTIES_LIST_EXT};
    VkFormatProperties2 fmt2 = {.sType = VK_STRUCTURE_TYPE_FORMAT_PROPERTIES_2, .pNext = &mod_list};
    host_vk.GetPhysicalDeviceFormatProperties2(host_vk.physical, format, &fmt2);
    if (mod_list.drmFormatModifierCount == 0) {
        pthread_mutex_unlock(&host_vk_lock);
        return 0;
    }
    VkDrmFormatModifierPropertiesEXT *props = calloc(mod_list.drmFormatModifierCount, sizeof *props);
    if (!props) {
        pthread_mutex_unlock(&host_vk_lock);
        return 0;
    }
    mod_list.pDrmFormatModifierProperties = props;
    host_vk.GetPhysicalDeviceFormatProperties2(host_vk.physical, format, &fmt2);

    uint64_t common[WSI_MAX_MODIFIERS];
    uint32_t common_planes[WSI_MAX_MODIFIERS];
    uint32_t common_count = 0;
    const VkFormatFeatureFlags needed_features = VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT | VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT;
    for (int g = 0; g < guest_count && common_count < WSI_MAX_MODIFIERS; g++) {
        if (guest_mods[g] == 0) continue;
        for (uint32_t h = 0; h < mod_list.drmFormatModifierCount; h++) {
            if (props[h].drmFormatModifier != guest_mods[g]) continue;
            if (props[h].drmFormatModifierPlaneCount == 0 || props[h].drmFormatModifierPlaneCount > WSI_MAX_PLANES) break;
            if ((props[h].drmFormatModifierTilingFeatures & needed_features) != needed_features) break;
            common[common_count] = guest_mods[g];
            common_planes[common_count] = props[h].drmFormatModifierPlaneCount;
            common_count++;
            break;
        }
    }
    free(props);
    if (common_count == 0) {
        pthread_mutex_unlock(&host_vk_lock);
        return 0;
    }

    VkAndroidHardwareBufferFormatPropertiesANDROID ahb_fmt = {
        .sType = VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_FORMAT_PROPERTIES_ANDROID,
    };
    VkAndroidHardwareBufferPropertiesANDROID ahb_props = {
        .sType = VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_PROPERTIES_ANDROID,
        .pNext = &ahb_fmt,
    };
    if (host_vk.GetAndroidHardwareBufferPropertiesANDROID(host_vk.device, ahb, &ahb_props) != VK_SUCCESS || !ahb_props.memoryTypeBits) {
        pthread_mutex_unlock(&host_vk_lock);
        return 0;
    }

    VkImageDrmFormatModifierListCreateInfoEXT list_info = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_DRM_FORMAT_MODIFIER_LIST_CREATE_INFO_EXT,
        .drmFormatModifierCount = common_count,
        .pDrmFormatModifiers = common,
    };
    VkExternalMemoryImageCreateInfo ext_img = {
        .sType = VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_IMAGE_CREATE_INFO,
        .pNext = &list_info,
        .handleTypes = VK_EXTERNAL_MEMORY_HANDLE_TYPE_ANDROID_HARDWARE_BUFFER_BIT_ANDROID,
    };
    VkImageCreateInfo ici = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO,
        .pNext = &ext_img,
        .imageType = VK_IMAGE_TYPE_2D,
        .format = ahb_fmt.format != VK_FORMAT_UNDEFINED ? ahb_fmt.format : format,
        .extent = {width, height, 1},
        .mipLevels = 1,
        .arrayLayers = 1,
        .samples = VK_SAMPLE_COUNT_1_BIT,
        .tiling = VK_IMAGE_TILING_DRM_FORMAT_MODIFIER_EXT,
        .usage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT,
        .sharingMode = VK_SHARING_MODE_EXCLUSIVE,
    };
    VkImage image = VK_NULL_HANDLE;
    if (host_vk.CreateImage(host_vk.device, &ici, NULL, &image) != VK_SUCCESS) {
        ext_img.pNext = NULL;
        ici.tiling = VK_IMAGE_TILING_OPTIMAL;
        if (host_vk.CreateImage(host_vk.device, &ici, NULL, &image) != VK_SUCCESS) {
            pthread_mutex_unlock(&host_vk_lock);
            return 0;
        }
    }

    VkMemoryDedicatedAllocateInfo ded = {.sType = VK_STRUCTURE_TYPE_MEMORY_DEDICATED_ALLOCATE_INFO, .image = image};
    VkImportAndroidHardwareBufferInfoANDROID imp = {
        .sType = VK_STRUCTURE_TYPE_IMPORT_ANDROID_HARDWARE_BUFFER_INFO_ANDROID,
        .pNext = &ded,
        .buffer = ahb,
    };
    VkMemoryAllocateInfo mai = {
        .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,
        .pNext = &imp,
        .allocationSize = ahb_props.allocationSize,
        .memoryTypeIndex = (uint32_t) __builtin_ctz(ahb_props.memoryTypeBits),
    };
    VkDeviceMemory mem = VK_NULL_HANDLE;
    int ok = host_vk.AllocateMemory(host_vk.device, &mai, NULL, &mem) == VK_SUCCESS &&
             host_vk.BindImageMemory(host_vk.device, image, mem, 0) == VK_SUCCESS;
    VkImageDrmFormatModifierPropertiesEXT chosen = {.sType = VK_STRUCTURE_TYPE_IMAGE_DRM_FORMAT_MODIFIER_PROPERTIES_EXT};
    if (ok) ok = host_vk.GetImageDrmFormatModifierPropertiesEXT(host_vk.device, image, &chosen) == VK_SUCCESS && chosen.drmFormatModifier != 0;

    uint32_t planes = 0;
    for (uint32_t c = 0; ok && c < common_count; c++) {
        if (common[c] == chosen.drmFormatModifier) {
            planes = common_planes[c];
            break;
        }
    }
    ok = ok && planes > 0;
    for (uint32_t p = 0; ok && p < planes; p++) {
        VkImageSubresource sub = {.aspectMask = VK_IMAGE_ASPECT_MEMORY_PLANE_0_BIT_EXT << p};
        VkSubresourceLayout layout = {0};
        host_vk.GetImageSubresourceLayout(host_vk.device, image, &sub, &layout);
        if (layout.offset > UINT32_MAX || layout.rowPitch == 0 || layout.rowPitch > UINT32_MAX) {
            ok = 0;
            break;
        }
        resp->offsets[p] = (uint32_t) layout.offset;
        resp->pitches[p] = (uint32_t) layout.rowPitch;
    }
    if (ok) {
        resp->modifier = chosen.drmFormatModifier;
        resp->plane_count = planes;
        resp->linear = 0;
        *alloc_size = (size_t) ahb_props.allocationSize;
    }
    host_vk.DestroyImage(host_vk.device, image, NULL);
    if (mem) host_vk.FreeMemory(host_vk.device, mem, NULL);
    pthread_mutex_unlock(&host_vk_lock);
    return ok;
}

JNIEXPORT jint JNICALL FN(wsiListen)(JNIEnv *env, jclass cls, jstring jpath) {
    const char *path = (*env)->GetStringUTFChars(env, jpath, NULL);
    struct sockaddr_un addr = {.sun_family = AF_UNIX};
    int fd = -1;
    if (strlen(path) < sizeof addr.sun_path) {
        strcpy(addr.sun_path, path);
        unlink(path);
        fd = socket(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, 0);
        if (fd >= 0 && (bind(fd, (struct sockaddr *) &addr, sizeof addr) != 0 || listen(fd, 8) != 0)) {
            close(fd);
            fd = -1;
        }
    }
    (*env)->ReleaseStringUTFChars(env, jpath, path);
    return fd;
}

JNIEXPORT jint JNICALL FN(peerPid)(JNIEnv *env, jclass cls, jint fd) {
    struct ucred peer;
    socklen_t length = sizeof peer;
    return getsockopt(fd, SOL_SOCKET, SO_PEERCRED, &peer, &length) == 0 ? peer.pid : -1;
}

#define WSI_WORDS 11

JNIEXPORT jboolean JNICALL FN(wsiReceive)(JNIEnv *env, jclass cls, jint fd, jintArray jout, jlongArray jmodifiers) {
    union {
        WsiMessage m;
        WsiCreateReq req;
    } pkt;
    struct iovec part = {&pkt, sizeof pkt};
    char control[CMSG_SPACE(sizeof(int))];
    struct msghdr header = {.msg_iov = &part, .msg_iovlen = 1, .msg_control = control, .msg_controllen = sizeof control};
    ssize_t n;
    do {
        n = recvmsg(fd, &header, MSG_CMSG_CLOEXEC);
    } while (n < 0 && errno == EINTR);
    int fence = -1;
    struct cmsghdr *c = n > 0 ? CMSG_FIRSTHDR(&header) : NULL;
    if (c && c->cmsg_level == SOL_SOCKET && c->cmsg_type == SCM_RIGHTS) memcpy(&fence, CMSG_DATA(c), sizeof fence);
    if (n == sizeof pkt.m && pkt.m.magic == WSI_MAGIC) {
        jint out[WSI_WORDS] = {0};
        memcpy(out, &pkt.m, sizeof pkt.m);
        out[8] = fence;
        (*env)->SetIntArrayRegion(env, jout, 0, WSI_WORDS, out);
        return JNI_TRUE;
    }
    if (n == sizeof pkt.req && pkt.req.magic == WSI_MAGIC && pkt.req.op == WSI_CREATE_V2) {
        int mc = min_i((int) pkt.req.modifier_count, WSI_MAX_MODIFIERS);
        if (mc < 0) mc = 0;
        jint out[WSI_WORDS] = {
            (jint) pkt.req.magic,
            (jint) pkt.req.op,
            (jint) pkt.req.target_id,
            (jint) pkt.req.width,
            (jint) pkt.req.height,
            (jint) pkt.req.count,
            (jint) pkt.req.flags,
            (jint) pkt.req.vk_format,
            fence,
            mc,
            (jint) pkt.req.colour_space,
        };
        (*env)->SetIntArrayRegion(env, jout, 0, WSI_WORDS, out);
        if (mc > 0 && jmodifiers) (*env)->SetLongArrayRegion(env, jmodifiers, 0, mc, (const jlong *) pkt.req.modifiers);
        return JNI_TRUE;
    }
    if (fence >= 0) close(fence);
    return JNI_FALSE;
}

static int allocate_swapchain_buffers(Swapchain *s, const AHardwareBuffer_Desc *desc, int wanted, int fds[WSI_IMAGES],
                                      int use_modifier, uint32_t vk_format, const uint64_t *mods, int mod_count,
                                      WsiCreateResp *resp) {
    s->count = 0;
    size_t alloc_size = 0;
    while (desc->width > 0 && desc->height > 0 && desc->width <= 16384 && desc->height <= 16384 && s->count < wanted) {
        AHardwareBuffer *buffer = NULL;
        if (AHardwareBuffer_allocate(desc, &buffer) != 0) break;
        AHardwareBuffer_Desc made;
        AHardwareBuffer_describe(buffer, &made);
        if (use_modifier) {
            WsiCreateResp cur = {0};
            size_t cur_size = 0;
            if (!host_vk_inspect(buffer, desc->width, desc->height, (VkFormat) vk_format, mods, mod_count, &cur, &cur_size) ||
                (s->count > 0 && (cur.modifier != resp->modifier || cur.plane_count != resp->plane_count ||
                                  memcmp(cur.offsets, resp->offsets, sizeof cur.offsets) != 0 ||
                                  memcmp(cur.pitches, resp->pitches, sizeof cur.pitches) != 0))) {
                AHardwareBuffer_release(buffer);
                break;
            }
            if (s->count == 0) {
                *resp = cur;
                alloc_size = cur_size;
            }
        } else {
            resp->plane_count = 1;
            resp->linear = 1;
            resp->modifier = 0;
            resp->offsets[0] = 0;
            resp->pitches[0] = made.stride * (uint32_t) bytes_per_pixel(s->layout);
            alloc_size = (size_t) resp->pitches[0] * made.height;
        }
        int dmabuf = buffer_dmabuf(buffer, alloc_size);
        if (dmabuf < 0) {
            AHardwareBuffer_release(buffer);
            break;
        }
        fds[s->count] = dmabuf;
        s->buffers[s->count++] = buffer;
    }
    if (wanted > 0 && s->count == wanted) return 1;
    for (int i = 0; i < s->count; i++) {
        close(fds[i]);
        AHardwareBuffer_release(s->buffers[i]);
    }
    s->count = 0;
    return 0;
}

static const uint32_t buffer_formats[] = {
    [LAYOUT_RGBA] = AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM,
    [LAYOUT_BGRA] = HAL_PIXEL_FORMAT_BGRA_8888,
    [LAYOUT_TEN_BITS] = AHARDWAREBUFFER_FORMAT_R10G10B10A2_UNORM,
    [LAYOUT_HDR10] = AHARDWAREBUFFER_FORMAT_R10G10B10A2_UNORM,
    [LAYOUT_SCRGB] = AHARDWAREBUFFER_FORMAT_R16G16B16A16_FLOAT,
};

static PixelLayout layout_of(int vk_format, int hdr10) {
    if (vk_format == VK_FORMAT_B8G8R8A8_UNORM || vk_format == VK_FORMAT_B8G8R8A8_SRGB) return LAYOUT_BGRA;
    if (vk_format == VK_FORMAT_A2B10G10R10_UNORM_PACK32) return hdr10 ? LAYOUT_HDR10 : LAYOUT_TEN_BITS;
    if (vk_format == VK_FORMAT_R16G16B16A16_SFLOAT) return LAYOUT_SCRGB;
    return LAYOUT_RGBA;
}

static int shows_scrgb(void);

static jboolean can_allocate(PixelLayout layout) {
    AHardwareBuffer_Desc desc = {
        .width = 64,
        .height = 64,
        .layers = 1,
        .format = buffer_formats[layout],
        .usage = AHARDWAREBUFFER_USAGE_GPU_FRAMEBUFFER | AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE | AHARDWAREBUFFER_USAGE_COMPOSER_OVERLAY,
    };
    return AHardwareBuffer_isSupported(&desc) != 0;
}

JNIEXPORT jboolean JNICALL FN(tenBitBuffers)(JNIEnv *env, jclass cls) { return can_allocate(LAYOUT_TEN_BITS); }

JNIEXPORT jboolean JNICALL FN(scrgbBuffers)(JNIEnv *env, jclass cls) { return shows_scrgb() && can_allocate(LAYOUT_SCRGB); }

JNIEXPORT void JNICALL FN(wsiAnswer)(JNIEnv *env, jclass cls, jint fd, jint shows) {
    wsi_send(fd, (WsiMessage) {WSI_MAGIC, WSI_QUERY, (uint32_t) shows}, NULL, 0);
}

JNIEXPORT void JNICALL FN(wsiHdrMetadata)(JNIEnv *env, jclass cls, jlong swapchain, jintArray jwords, jint first) {
    Swapchain *s = (Swapchain *) (intptr_t) swapchain;
    jint words[HDR_METADATA_WORDS];
    (*env)->GetIntArrayRegion(env, jwords, first, HDR_METADATA_WORDS, words);
    for (int i = 0; i < HDR_METADATA_WORDS; i++) atomic_store(&s->metadata[i], (uint32_t) words[i]);
    atomic_store(&s->has_metadata, 1);
}

JNIEXPORT jlong JNICALL FN(wsiCreate)(JNIEnv *env, jclass cls, jint fd, jint width, jint height, jint count, jboolean v2,
                                      jint vk_format, jboolean hdr10, jlongArray jmodifiers, jint mod_count) {
    Swapchain *s = calloc(1, sizeof *s);
    if (!s) return 0;
    atomic_init(&s->refs, 1);
    s->socket = fd;
    s->width = width;
    s->height = height;
    s->layout = v2 ? layout_of(vk_format, hdr10) : LAYOUT_RGBA;
    const uint32_t buffer_format = buffer_formats[s->layout];
    int fds[WSI_IMAGES];
    int wanted = min_i(count, WSI_IMAGES);
    uint64_t mods[WSI_MAX_MODIFIERS] = {0};
    int mc = v2 && jmodifiers ? min_i(max_i(mod_count, 0), WSI_MAX_MODIFIERS) : 0;
    if (mc > 0) (*env)->GetLongArrayRegion(env, jmodifiers, 0, mc, (jlong *) mods);

    WsiCreateResp resp = {0};
    int ok = 0;
    if (v2 && mc > 0) {
        AHardwareBuffer_Desc compressed = {
            .width = (uint32_t) width,
            .height = (uint32_t) height,
            .layers = 1,
            .format = buffer_format,
            .usage = AHARDWAREBUFFER_USAGE_GPU_FRAMEBUFFER | AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE |
                     AHARDWAREBUFFER_USAGE_COMPOSER_OVERLAY,
        };
        ok = allocate_swapchain_buffers(s, &compressed, wanted, fds, 1, (uint32_t) vk_format, mods, mc, &resp);
    }
    if (!ok) {
        memset(&resp, 0, sizeof resp);
        AHardwareBuffer_Desc linear = {
            .width = (uint32_t) width,
            .height = (uint32_t) height,
            .layers = 1,
            .format = buffer_format,
            .usage = AHARDWAREBUFFER_USAGE_GPU_FRAMEBUFFER | AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE |
                     AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN | AHARDWAREBUFFER_USAGE_COMPOSER_OVERLAY,
        };
        ok = allocate_swapchain_buffers(s, &linear, wanted, fds, 0, (uint32_t) vk_format, NULL, 0, &resp);
    }
    s->linear = resp.linear;
    s->modifier = resp.modifier;
    if (v2) {
        resp.magic = WSI_MAGIC;
        resp.op = WSI_CREATE_V2;
        resp.count = ok ? (uint32_t) s->count : 0;
        resp.flags = WSI_TELLS_SHOWN;
        wsi_send_bytes(fd, &resp, sizeof resp, fds, ok ? s->count : 0);
    } else {
        wsi_send(fd, (WsiMessage) {WSI_MAGIC, WSI_CREATE, ok ? (uint32_t) s->count : 0, resp.pitches[0], WSI_TELLS_SHOWN}, fds,
                 ok ? s->count : 0);
    }
    for (int i = 0; i < s->count; i++) close(fds[i]);
    if (ok) {
        if (!s->linear) __android_log_print(ANDROID_LOG_INFO, TAG, "wsi modifier 0x%llx (%u planes)", (unsigned long long) s->modifier, resp.plane_count);
        return (jlong) (intptr_t) s;
    }
    free(s);
    return 0;
}

JNIEXPORT void JNICALL FN(wsiRelease)(JNIEnv *env, jclass cls, jlong swapchain, jint index, jint fence) {
    swapchain_release((Swapchain *) (intptr_t) swapchain, index, fence);
}

JNIEXPORT void JNICALL FN(wsiShown)(JNIEnv *env, jclass cls, jlong swapchain, jlong id) {
    wsi_send(((Swapchain *) (intptr_t) swapchain)->socket, (WsiMessage) {WSI_MAGIC, WSI_SHOWN, (uint32_t) id, (uint32_t) ((uint64_t) id >> 32)}, NULL, 0);
}

JNIEXPORT void JNICALL FN(wsiFree)(JNIEnv *env, jclass cls, jlong swapchain) {
    swapchain_unref((Swapchain *) (intptr_t) swapchain);
}

#define OVERLAY_BUFFERS 3

typedef struct {
    atomic_int refs;
    int width, height;
    AHardwareBuffer *buffers[OVERLAY_BUFFERS];
    ARect drawn[OVERLAY_BUFFERS];
    int fences[OVERLAY_BUFFERS];
    pthread_mutex_t lock;
} OverlayPool;

static void overlay_pool_unref(OverlayPool *p) {
    if (!p || atomic_fetch_sub(&p->refs, 1) != 1) return;
    for (int i = 0; i < OVERLAY_BUFFERS; i++) {
        if (p->fences[i] >= 0) close(p->fences[i]);
        if (p->buffers[i]) AHardwareBuffer_release(p->buffers[i]);
    }
    pthread_mutex_destroy(&p->lock);
    free(p);
}

static OverlayPool *overlay_pool_create(int width, int height) {
    if (width <= 0 || height <= 0 || width > 16384 || height > 16384) return NULL;
    OverlayPool *p = calloc(1, sizeof *p);
    if (!p) return NULL;
    atomic_init(&p->refs, 1);
    pthread_mutex_init(&p->lock, NULL);
    p->width = width;
    p->height = height;
    for (int i = 0; i < OVERLAY_BUFFERS; i++) p->fences[i] = -1;
    AHardwareBuffer_Desc desc = {
        .width = (uint32_t) width,
        .height = (uint32_t) height,
        .layers = 1,
        .format = AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM,
        .usage = AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN | AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE |
                 AHARDWAREBUFFER_USAGE_COMPOSER_OVERLAY,
    };
    for (int i = 0; i < OVERLAY_BUFFERS; i++) {
        if (AHardwareBuffer_allocate(&desc, &p->buffers[i]) != 0) {
            overlay_pool_unref(p);
            return NULL;
        }
        AHardwareBuffer_Desc made;
        AHardwareBuffer_describe(p->buffers[i], &made);
        void *bits = NULL;
        if (AHardwareBuffer_lock(p->buffers[i], AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN, -1, NULL, &bits) == 0) {
            memset(bits, 0, (size_t) made.stride * made.height * 4);
            AHardwareBuffer_unlock(p->buffers[i], NULL);
        }
    }
    return p;
}

// Locking less than the whole window makes Android copy the rest of the frame over from the buffer on screen, a
// full-window memmove that cost more than all our drawing. The caller keeps, per buffer, what that buffer has missed
// since it was last drawn, and repaints just that.
typedef struct {
    ANativeWindow *window;
    ANativeWindow_Buffer buf;
    ARect dirty;
    int locked;
    int translucent;
    ASurfaceControl *plane;
    int plane_scrgb;
    Swapchain *shown;
    int shown_index;
    ASurfaceControl *overlay;
    OverlayPool *overlay_pool;
    int overlay_slot;
    int overlay_shown;
    int overlay_locked;
    uint32_t *overlay_bits;
    int overlay_stride;
    ARect overlay_dirty;
} Window;

typedef struct {
    ASurfaceControl *plane;
    Swapchain *swapchain;
    int index;
    int64_t presented_token;
} Completed;

typedef struct {
    int64_t token, latched;
    ASurfaceControl *plane;
    int fence;
} Presented;

enum { NOT_SHOWN = -1, LATCHED = 0, MEASURED = 1 };

static int presented_pipe[2] = {-1, -1};
static pthread_once_t presented_once = PTHREAD_ONCE_INIT;

static void open_presented_pipe(void) {
    if (pipe2(presented_pipe, O_CLOEXEC) != 0) __android_log_print(ANDROID_LOG_WARN, TAG, "no pipe for presentation times: %d", errno);
}

typedef struct {
    ASurfaceControl *overlay;
    OverlayPool *pool;
    int slot;
} OverlayReplaced;

static void on_complete(void *context, ASurfaceTransactionStats *stats) {
    Completed *c = context;
    if (c->swapchain) {
        swapchain_release(c->swapchain, c->index, ASurfaceTransactionStats_getPreviousReleaseFenceFd(stats, c->plane));
        swapchain_unref(c->swapchain);
    }
    if (c->presented_token) {
        Presented p = {c->presented_token, ASurfaceTransactionStats_getLatchTime(stats), c->plane,
                       ASurfaceTransactionStats_getPresentFenceFd(stats)};
        if (write(presented_pipe[1], &p, sizeof p) != sizeof p && p.fence >= 0) close(p.fence);
    }
    free(c);
}

static void on_overlay_replaced(void *context, ASurfaceTransactionStats *stats) {
    OverlayReplaced *r = context;
    int fence = ASurfaceTransactionStats_getPreviousReleaseFenceFd(stats, r->overlay);
    pthread_mutex_lock(&r->pool->lock);
    if (r->pool->fences[r->slot] >= 0) close(r->pool->fences[r->slot]);
    r->pool->fences[r->slot] = fence;
    pthread_mutex_unlock(&r->pool->lock);
    overlay_pool_unref(r->pool);
    free(r);
}

typedef void (*SetBackPressure)(ASurfaceTransaction *, ASurfaceControl *, bool);

static void set_back_pressure(ASurfaceTransaction *t, ASurfaceControl *plane, bool enabled) {
    SetBackPressure set = (SetBackPressure) dlsym(RTLD_DEFAULT, "ASurfaceTransaction_setEnableBackPressure");
    if (set) set(t, plane, enabled);
}

static void release_shown(Window *win, ASurfaceTransaction *t, int64_t presented_token) {
    if (!win->shown && !presented_token) return;
    Completed *c = malloc(sizeof *c);
    if (c) {
        *c = (Completed) {win->plane, win->shown, win->shown_index, presented_token};
        ASurfaceTransaction_setOnComplete(t, c, on_complete);
    }
    win->shown = NULL;
}

static void release_overlay_shown(Window *win, ASurfaceTransaction *t) {
    if (win->overlay_shown < 0 || !win->overlay_pool) return;
    OverlayReplaced *r = malloc(sizeof *r);
    if (r) {
        atomic_fetch_add(&win->overlay_pool->refs, 1);
        *r = (OverlayReplaced) {win->overlay, win->overlay_pool, win->overlay_shown};
        ASurfaceTransaction_setOnComplete(t, r, on_overlay_replaced);
    }
    win->overlay_shown = -1;
}

static void hide_plane(Window *win) {
    if (!win->plane) return;
    ASurfaceTransaction *t = ASurfaceTransaction_create();
    release_shown(win, t, 0);
    ASurfaceTransaction_reparent(t, win->plane, NULL);
    ASurfaceTransaction_apply(t);
    ASurfaceTransaction_delete(t);
    ASurfaceControl_release(win->plane);
    win->plane = NULL;
    win->plane_scrgb = 0;
}

static void hide_overlay(Window *win) {
    if (win->overlay_locked && win->overlay_pool) {
        AHardwareBuffer_unlock(win->overlay_pool->buffers[win->overlay_slot], NULL);
        win->overlay_locked = 0;
        win->overlay_bits = NULL;
    }
    if (win->overlay) {
        ASurfaceTransaction *t = ASurfaceTransaction_create();
        release_overlay_shown(win, t);
        ASurfaceTransaction_reparent(t, win->overlay, NULL);
        ASurfaceTransaction_apply(t);
        ASurfaceTransaction_delete(t);
        ASurfaceControl_release(win->overlay);
        win->overlay = NULL;
    }
    if (win->overlay_pool) {
        overlay_pool_unref(win->overlay_pool);
        win->overlay_pool = NULL;
    }
    win->overlay_shown = -1;
}

JNIEXPORT jlong JNICALL FN(windowCreate)(JNIEnv *env, jclass cls, jobject surface, jint width, jint height, jboolean translucent) {
    ANativeWindow *w = ANativeWindow_fromSurface(env, surface);
    if (!w) return 0;
    // Opaque unless translucent: we fill every pixel, so SurfaceFlinger needn't blend the window.
    if (ANativeWindow_setBuffersGeometry(w, width, height, translucent ? WINDOW_FORMAT_RGBA_8888 : WINDOW_FORMAT_RGBX_8888) != 0) {
        ANativeWindow_release(w);
        return 0;
    }
    Window *win = calloc(1, sizeof(Window));
    win->window = w;
    win->translucent = translucent;
    win->overlay_shown = -1;
    return (jlong) (intptr_t) win;
}

JNIEXPORT jboolean JNICALL FN(windowResize)(JNIEnv *env, jclass cls, jlong ptr, jint width, jint height) {
    Window *win = (Window *) (intptr_t) ptr;
    int format = win->translucent ? WINDOW_FORMAT_RGBA_8888 : WINDOW_FORMAT_RGBX_8888;
    return ANativeWindow_setBuffersGeometry(win->window, width, height, format) == 0;
}

JNIEXPORT void JNICALL FN(windowRelease)(JNIEnv *env, jclass cls, jlong ptr) {
    Window *win = (Window *) (intptr_t) ptr;
    if (!win) return;
    hide_overlay(win);
    hide_plane(win);
    if (win->locked) ANativeWindow_unlockAndPost(win->window);
    ANativeWindow_release(win->window);
    free(win);
}

// The address of the locked buffer's pixels, which is all Android tells about which of the window's few buffers this
// is, or 0 if the lock failed. Nothing may be drawn before windowClear.
JNIEXPORT jlong JNICALL FN(windowBegin)(JNIEnv *env, jclass cls, jlong ptr) {
    Window *win = (Window *) (intptr_t) ptr;
    if (ANativeWindow_lock(win->window, &win->buf, NULL) != 0) return 0;
    win->locked = 1;
    win->dirty = (ARect) {0, 0, 0, 0};
    return (jlong) (intptr_t) win->buf.bits;
}

// A fingerprint of the locked buffer, taken after drawing and again at its next lock, tells a buffer that still holds
// our last frame from another one that Android has since put at the same address. (A new buffer is zeroed and an
// opaque window has alpha 255 everywhere, so those never match; a translucent window whose samples are all fully
// transparent is the one case it can't tell.)
JNIEXPORT jlong JNICALL FN(windowCanary)(JNIEnv *env, jclass cls, jlong ptr) {
    Window *win = (Window *) (intptr_t) ptr;
    if (!win->locked) return 0;
    const ANativeWindow_Buffer *b = &win->buf;
    uint64_t h = 0xcbf29ce484222325ull;
    const uint32_t geometry[] = {(uint32_t) b->width, (uint32_t) b->height, (uint32_t) b->stride, (uint32_t) b->format};
    for (int i = 0; i < 4; i++) h = (h ^ geometry[i]) * 0x100000001b3ull;
    const uint32_t *px = b->bits;
    for (int j = 0; j < 4; j++) {
        const uint32_t *row = px + (size_t) (b->height * (2 * j + 1) / 8) * b->stride;
        for (int i = 0; i < 4; i++) h = (h ^ row[b->width * (2 * i + 1) / 8]) * 0x100000001b3ull;
    }
    return (jlong) h;
}

// Blits are clipped to dirty (left, top, right, bottom). The first count rects of fills (the same form) are filled
// with background, 0xAARRGGBB, whose alpha only a translucent window keeps.
JNIEXPORT void JNICALL FN(windowClear)(JNIEnv *env, jclass cls, jlong ptr, jintArray jdirty, jintArray jfills, jint count,
                                       jint background) {
    Window *win = (Window *) (intptr_t) ptr;
    if (!win->locked) return;
    jint d[4];
    (*env)->GetIntArrayRegion(env, jdirty, 0, 4, d);
    ARect r = {.left = max_i(d[0], 0), .top = max_i(d[1], 0), .right = min_i(d[2], win->buf.width), .bottom = min_i(d[3], win->buf.height)};
    win->dirty = r;
    if (count <= 0 || (*env)->GetArrayLength(env, jfills) < count * 4) return;

    uint32_t bg = (uint32_t) background;
    uint32_t fill = 0xff000000u | ((bg & 0xffu) << 16) | (bg & 0xff00u) | ((bg >> 16) & 0xffu);
    if (win->translucent) {
        uint32_t a = bg >> 24;
        uint32_t rb = ((fill & 0x00ff00ffu) * a + 0x00800080u) >> 8 & 0x00ff00ffu;
        uint32_t g = ((fill & 0x0000ff00u) * a + 0x00008000u) >> 8 & 0x0000ff00u;
        fill = (a << 24) | rb | g;
    }
    jint *fills = (*env)->GetIntArrayElements(env, jfills, NULL);
    if (!fills) return;
    uint32_t *px = win->buf.bits;
    for (int i = 0; i < count; i++) {
        int x0 = max_i(fills[i * 4], r.left), y0 = max_i(fills[i * 4 + 1], r.top);
        int x1 = min_i(fills[i * 4 + 2], r.right), y1 = min_i(fills[i * 4 + 3], r.bottom);
        for (int y = y0; y < y1; y++) {
            uint32_t *row = px + (size_t) y * win->buf.stride;
            for (int x = x0; x < x1; x++) row[x] = fill;
        }
    }
    (*env)->ReleaseIntArrayElements(env, jfills, fills, JNI_ABORT);
}

JNIEXPORT jboolean JNICALL FN(storeOpaque)(JNIEnv *env, jclass cls, jlong store) {
    Store *st = (Store *) (intptr_t) store;
    return st && !st->translucent;
}

static Clip clip_of(ARect r) { return (Clip) {r.left, r.top, r.right, r.bottom}; }

JNIEXPORT void JNICALL FN(windowBlit)(JNIEnv *env, jclass cls, jlong ptr, jlong store, jint dx, jint dy, jint dw, jint dh,
                                      jboolean opaque, jint alpha, jint srcX16, jint srcY16, jint srcW16, jint srcH16) {
    Window *win = (Window *) (intptr_t) ptr;
    if (!win->locked) return;
    blit_pixels(win->buf.bits, win->buf.stride, clip_of(win->dirty), win->translucent, (const Store *) (intptr_t) store, dx, dy, dw, dh,
                opaque, (uint32_t) alpha, srcX16, srcY16, srcW16, srcH16);
}

JNIEXPORT jboolean JNICALL FN(windowOverlayBegin)(JNIEnv *env, jclass cls, jlong ptr, jint width, jint height, jintArray jbounds) {
    Window *win = (Window *) (intptr_t) ptr;
    if (!win || width <= 0 || height <= 0) return JNI_FALSE;
    if (!win->overlay) win->overlay = ASurfaceControl_createFromWindow(win->window, "overlay");
    if (!win->overlay) return JNI_FALSE;
    if (!win->overlay_pool || win->overlay_pool->width != width || win->overlay_pool->height != height) {
        if (win->overlay_pool) {
            ASurfaceTransaction *t = ASurfaceTransaction_create();
            release_overlay_shown(win, t);
            ASurfaceTransaction_apply(t);
            ASurfaceTransaction_delete(t);
            overlay_pool_unref(win->overlay_pool);
        }
        win->overlay_pool = overlay_pool_create(width, height);
        win->overlay_slot = 0;
        win->overlay_shown = -1;
        if (!win->overlay_pool) return JNI_FALSE;
    }
    OverlayPool *pool = win->overlay_pool;
    int slot = win->overlay_slot;
    if (slot == win->overlay_shown) slot = (slot + 1) % OVERLAY_BUFFERS;
    win->overlay_slot = slot;

    int fence = -1;
    pthread_mutex_lock(&pool->lock);
    fence = pool->fences[slot];
    pool->fences[slot] = -1;
    pthread_mutex_unlock(&pool->lock);
    if (fence >= 0) {
        struct pollfd done = {fence, POLLIN, 0};
        poll(&done, 1, 1000);
        close(fence);
    }

    AHardwareBuffer_Desc desc;
    AHardwareBuffer_describe(pool->buffers[slot], &desc);
    void *bits = NULL;
    if (AHardwareBuffer_lock(pool->buffers[slot], AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN, -1, NULL, &bits) != 0) return JNI_FALSE;
    win->overlay_locked = 1;
    win->overlay_bits = (uint32_t *) bits;
    win->overlay_stride = (int) desc.stride;

    ARect prev = pool->drawn[slot];
    for (int y = max_i(prev.top, 0); y < min_i(prev.bottom, height); y++) {
        int x0 = max_i(prev.left, 0), x1 = min_i(prev.right, width);
        if (x0 < x1) memset(win->overlay_bits + (size_t) y * win->overlay_stride + x0, 0, (size_t) (x1 - x0) * 4);
    }

    jint b[4];
    (*env)->GetIntArrayRegion(env, jbounds, 0, 4, b);
    ARect cur = {.left = max_i(b[0], 0), .top = max_i(b[1], 0), .right = min_i(b[2], width), .bottom = min_i(b[3], height)};
    win->overlay_dirty = cur;
    pool->drawn[slot] = cur;
    return JNI_TRUE;
}

JNIEXPORT void JNICALL FN(windowOverlayBlit)(JNIEnv *env, jclass cls, jlong ptr, jlong store, jint dx, jint dy, jint dw, jint dh,
                                             jboolean opaque, jint alpha, jint srcX16, jint srcY16, jint srcW16, jint srcH16) {
    Window *win = (Window *) (intptr_t) ptr;
    if (!win || !win->overlay_locked) return;
    blit_pixels(win->overlay_bits, win->overlay_stride, clip_of(win->overlay_dirty), 1, (const Store *) (intptr_t) store, dx, dy, dw, dh,
                opaque, (uint32_t) alpha, srcX16, srcY16, srcW16, srcH16);
}

JNIEXPORT void JNICALL FN(windowOverlayEnd)(JNIEnv *env, jclass cls, jlong ptr) {
    Window *win = (Window *) (intptr_t) ptr;
    if (!win || !win->overlay_locked || !win->overlay_pool || !win->overlay) return;
    OverlayPool *pool = win->overlay_pool;
    int slot = win->overlay_slot;
    int fence = -1;
    AHardwareBuffer_unlock(pool->buffers[slot], &fence);
    win->overlay_locked = 0;
    win->overlay_bits = NULL;

    ASurfaceTransaction *t = ASurfaceTransaction_create();
    release_overlay_shown(win, t);
    ASurfaceTransaction_setBuffer(t, win->overlay, pool->buffers[slot], fence);
    win->overlay_shown = slot;
    win->overlay_slot = (slot + 1) % OVERLAY_BUFFERS;
    ARect full = {0, 0, pool->width, pool->height};
    ASurfaceTransaction_setGeometry(t, win->overlay, &full, &full, ANATIVEWINDOW_TRANSFORM_IDENTITY);
    ASurfaceTransaction_setBufferTransparency(t, win->overlay, ASURFACE_TRANSACTION_TRANSPARENCY_TRANSLUCENT);
    ASurfaceTransaction_setVisibility(t, win->overlay, ASURFACE_TRANSACTION_VISIBILITY_SHOW);
    ASurfaceTransaction_setZOrder(t, win->overlay, 2);
    ASurfaceTransaction_apply(t);
    ASurfaceTransaction_delete(t);
}

JNIEXPORT void JNICALL FN(windowHideOverlay)(JNIEnv *env, jclass cls, jlong ptr) {
    hide_overlay((Window *) (intptr_t) ptr);
}

static float low_half(uint32_t word, float steps) { return (float) (word & 0xffffu) / steps; }

static float high_half(uint32_t word, float steps) { return (float) (word >> 16) / steps; }

typedef struct ScrgbLuts ScrgbLuts;

static struct {
    void (*set_ratio)(ASurfaceTransaction *, ASurfaceControl *, float, float);
    void (*set_luts)(ASurfaceTransaction *, ASurfaceControl *, const ScrgbLuts *);
    ScrgbLuts *darker;
} scrgb;
static pthread_once_t scrgb_once = PTHREAD_ONCE_INIT;

static void open_scrgb(void) {
    void *(*create_entry)(float *, int32_t, int32_t, int32_t) = dlsym(RTLD_DEFAULT, "ADisplayLutsEntry_createEntry");
    ScrgbLuts *(*create)(void) = dlsym(RTLD_DEFAULT, "ADisplayLuts_create");
    void (*set_entries)(ScrgbLuts *, void **, int32_t) = dlsym(RTLD_DEFAULT, "ADisplayLuts_setEntries");
    scrgb.set_ratio = dlsym(RTLD_DEFAULT, "ASurfaceTransaction_setExtendedRangeBrightness");
    scrgb.set_luts = dlsym(RTLD_DEFAULT, "ASurfaceTransaction_setLuts");
    if (!create_entry || !create || !set_entries || !scrgb.set_ratio || !scrgb.set_luts) return;
    float gains[] = {SCRGB_ONE_NITS / SDR_WHITE_NITS, SCRGB_ONE_NITS / SDR_WHITE_NITS};
    void *entry = create_entry(gains, 2, LUT_ONE_DIMENSION, LUT_KEY_MAX_RGB);
    scrgb.darker = create();
    set_entries(scrgb.darker, &entry, 1);
}

static int shows_scrgb(void) {
    pthread_once(&scrgb_once, open_scrgb);
    return scrgb.darker != NULL;
}

static void set_scrgb(ASurfaceTransaction *t, Window *win, int wanted) {
    if (wanted == win->plane_scrgb || !shows_scrgb()) return;
    scrgb.set_luts(t, win->plane, wanted ? scrgb.darker : NULL);
    scrgb.set_ratio(t, win->plane, wanted ? LEAST_HDR_RATIO : 1.0f, PQ_PEAK_NITS / SDR_WHITE_NITS);
    win->plane_scrgb = wanted;
}

static void set_colours(ASurfaceTransaction *t, Window *win, Swapchain *s, int hdr_nits) {
    ASurfaceControl *plane = win->plane;
    int linear = s->layout == LAYOUT_SCRGB;
    int hdr = !linear && (hdr_nits >= 0 || s->layout == LAYOUT_HDR10);
    ASurfaceTransaction_setBufferDataSpace(t, plane, linear ? ADATASPACE_SCRGB_LINEAR : hdr ? ADATASPACE_BT2020_PQ : ADATASPACE_UNKNOWN);
    set_scrgb(t, win, linear);
    ASurfaceTransaction_setHdrMetadata_smpte2086(t, plane, NULL);
    ASurfaceTransaction_setHdrMetadata_cta861_3(t, plane, NULL);
    if (!hdr) return;
    if (!atomic_load(&s->has_metadata)) {
        struct AHdrMetadata_cta861_3 content = {.maxContentLightLevel = (float) hdr_nits, .maxFrameAverageLightLevel = 0};
        if (hdr_nits > 0) ASurfaceTransaction_setHdrMetadata_cta861_3(t, plane, &content);
        return;
    }
    uint32_t m[HDR_METADATA_WORDS];
    for (int i = 0; i < HDR_METADATA_WORDS; i++) m[i] = atomic_load(&s->metadata[i]);
    if (m[5] & 0xffffu) {
        struct AHdrMetadata_cta861_3 content = {.maxContentLightLevel = low_half(m[5], 1), .maxFrameAverageLightLevel = high_half(m[5], 1)};
        ASurfaceTransaction_setHdrMetadata_cta861_3(t, plane, &content);
        return;
    }
    struct AHdrMetadata_smpte2086 screen = {
        .displayPrimaryRed = {low_half(m[0], 50000), high_half(m[0], 50000)},
        .displayPrimaryGreen = {low_half(m[1], 50000), high_half(m[1], 50000)},
        .displayPrimaryBlue = {low_half(m[2], 50000), high_half(m[2], 50000)},
        .whitePoint = {low_half(m[3], 50000), high_half(m[3], 50000)},
        .maxLuminance = low_half(m[4], 1),
        .minLuminance = high_half(m[4], 10000),
    };
    ASurfaceTransaction_setHdrMetadata_smpte2086(t, plane, &screen);
}

JNIEXPORT jboolean JNICALL FN(windowPresent)(JNIEnv *env, jclass cls, jlong ptr, jlong swapchain, jint index, jint fence, jint x,
                                             jint y, jint width, jint height, jint alpha, jboolean queued, jlong presented_token,
                                             jint hdr_nits) {
    Window *win = (Window *) (intptr_t) ptr;
    Swapchain *s = (Swapchain *) (intptr_t) swapchain;
    if (!win->plane) win->plane = ASurfaceControl_createFromWindow(win->window, "vulkan");
    if (!win->plane || index < 0 || index >= s->count) {
        if (fence >= 0) close(fence);
        return JNI_FALSE;
    }
    if (presented_token) pthread_once(&presented_once, open_presented_pipe);
    ASurfaceTransaction *t = ASurfaceTransaction_create();
    if (win->shown != s || win->shown_index != index) {
        release_shown(win, t, presented_token);
        ASurfaceTransaction_setBuffer(t, win->plane, s->buffers[index], fence);
        set_colours(t, win, s, hdr_nits);
        atomic_fetch_add(&s->refs, 1);
        win->shown = s;
        win->shown_index = index;
    } else {
        if (fence >= 0) close(fence);
        Completed *c = presented_token ? calloc(1, sizeof *c) : NULL;
        if (c) {
            c->plane = win->plane;
            c->presented_token = presented_token;
            ASurfaceTransaction_setOnComplete(t, c, on_complete);
        }
    }
    ARect from = {0, 0, s->width, s->height};
    ARect to = {x, y, x + width, y + height};
    ASurfaceTransaction_setGeometry(t, win->plane, &from, &to, ANATIVEWINDOW_TRANSFORM_IDENTITY);
    // Android composes an opaque buffer of half floats with a blend that cuts everything above 1.0.
    ASurfaceTransaction_setBufferTransparency(
        t, win->plane, s->layout == LAYOUT_SCRGB ? ASURFACE_TRANSACTION_TRANSPARENCY_TRANSLUCENT : ASURFACE_TRANSACTION_TRANSPARENCY_OPAQUE);
    ASurfaceTransaction_setVisibility(t, win->plane, ASURFACE_TRANSACTION_VISIBILITY_SHOW);
    ASurfaceTransaction_setZOrder(t, win->plane, 1);
    ASurfaceTransaction_setBufferAlpha(t, win->plane, (float) alpha / 255.0f);
    set_back_pressure(t, win->plane, queued);
    ASurfaceTransaction_apply(t);
    ASurfaceTransaction_delete(t);
    return JNI_TRUE;
}

static int64_t signalled_at(int fence, int timeout_ms) {
    struct pollfd done = {fence, POLLIN, 0};
    struct sync_file_info *info = fence >= 0 && poll(&done, 1, timeout_ms) > 0 ? sync_file_info(fence) : NULL;
    if (!info) return 0;
    const struct sync_fence_info *fences = sync_get_fence_info(info);
    int64_t at = 0;
    for (uint32_t i = 0; info->status == 1 && i < info->num_fences; i++) {
        if ((int64_t) fences[i].timestamp_ns > at) at = (int64_t) fences[i].timestamp_ns;
    }
    sync_file_info_free(info);
    return at;
}

static int read_presented(Presented *p) {
    ssize_t n;
    while ((n = read(presented_pipe[0], p, sizeof *p)) < 0 && errno == EINTR) {
    }
    return n == sizeof *p;
}

JNIEXPORT jboolean JNICALL FN(nextPresented)(JNIEnv *env, jclass cls, jlongArray out) {
    static Presented following;
    static int has_following;
    pthread_once(&presented_once, open_presented_pipe);
    Presented p = following;
    if (!has_following && !read_presented(&p)) return JNI_FALSE;
    int64_t at = signalled_at(p.fence, 1000);
    if (p.fence >= 0) close(p.fence);
    struct pollfd more = {presented_pipe[0], POLLIN, 0};
    has_following = poll(&more, 1, 0) > 0 && read_presented(&following);
    int replaced = has_following && following.plane == p.plane &&
                   (following.latched == p.latched || (at > 0 && signalled_at(following.fence, 0) == at));
    jlong result[3] = {p.token, at > 0 ? at : p.latched, at > 0 ? MEASURED : LATCHED};
    if (p.latched <= 0 || replaced) result[2] = NOT_SHOWN;
    (*env)->SetLongArrayRegion(env, out, 0, 3, result);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL FN(windowHidePlane)(JNIEnv *env, jclass cls, jlong ptr) {
    hide_plane((Window *) (intptr_t) ptr);
}

JNIEXPORT void JNICALL FN(windowBlitBuffer)(JNIEnv *env, jclass cls, jlong ptr, jlong swapchain, jint index, jint fence, jint dx,
                                            jint dy, jint dw, jint dh, jint alpha) {
    Window *win = (Window *) (intptr_t) ptr;
    Swapchain *s = (Swapchain *) (intptr_t) swapchain;
    if (fence >= 0) {
        struct pollfd done = {fence, POLLIN, 0};
        poll(&done, 1, 1000);
        close(fence);
    }
    if (!win->locked || !s->linear || index < 0 || index >= s->count || dw <= 0 || dh <= 0) return;
    int x0 = max_i(dx, win->dirty.left), y0 = max_i(dy, win->dirty.top);
    int x1 = min_i(dx + dw, win->dirty.right), y1 = min_i(dy + dh, win->dirty.bottom);
    if (x0 >= x1 || y0 >= y1) return;
    AHardwareBuffer_Desc desc;
    AHardwareBuffer_describe(s->buffers[index], &desc);
    void *bits = NULL;
    if (AHardwareBuffer_lock(s->buffers[index], AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN, -1, NULL, &bits) != 0) return;
    uint32_t sx = (uint32_t) (((uint64_t) s->width << 16) / (uint32_t) dw);
    uint32_t sy = (uint32_t) (((uint64_t) s->height << 16) / (uint32_t) dh);
    for (int y = y0; y < y1; y++) {
        const uint8_t *src = (const uint8_t *) bits + (size_t) (((uint32_t) (y - dy) * sy) >> 16) * desc.stride * (size_t) bytes_per_pixel(s->layout);
        uint32_t *dst = (uint32_t *) win->buf.bits + (size_t) y * win->buf.stride;
        for (int x = x0; x < x1; x++) {
            uint32_t at = ((uint32_t) (x - dx) * sx) >> 16;
            uint32_t pixel = s->layout == LAYOUT_SCRGB ? scrgb_to_rgba(((const uint64_t *) src)[at]) : to_rgba(((const uint32_t *) src)[at], s->layout);
            dst[x] = alpha == 255 ? pixel : blended(dst[x], faded(pixel, (uint32_t) alpha), win->translucent);
        }
    }
    AHardwareBuffer_unlock(s->buffers[index], NULL);
}

JNIEXPORT void JNICALL FN(windowEnd)(JNIEnv *env, jclass cls, jlong ptr) {
    Window *win = (Window *) (intptr_t) ptr;
    if (!win->locked) return;
    win->locked = 0;
    ANativeWindow_unlockAndPost(win->window);
}

JNIEXPORT jboolean JNICALL FN(postBgraColor)(JNIEnv *env, jclass cls, jobject surface, jint width, jint height, jint argb) {
    ANativeWindow *window = ANativeWindow_fromSurface(env, surface);
    if (!window) return JNI_FALSE;
    ANativeWindow_Buffer buffer;
    int locked = ANativeWindow_setBuffersGeometry(window, width, height, HAL_PIXEL_FORMAT_BGRA_8888) == 0 &&
                 ANativeWindow_lock(window, &buffer, NULL) == 0;
    int bgra = locked && buffer.format == HAL_PIXEL_FORMAT_BGRA_8888;
    if (bgra) {
        uint32_t *row = buffer.bits;
        for (int y = 0; y < buffer.height; y++, row += buffer.stride) {
            for (int x = 0; x < buffer.width; x++) row[x] = (uint32_t) argb;
        }
    }
    int posted = locked && ANativeWindow_unlockAndPost(window) == 0;
    ANativeWindow_release(window);
    return bgra && posted;
}

JNIEXPORT jstring JNICALL FN(systemProperty)(JNIEnv *env, jclass cls, jstring jname) {
    char value[PROP_VALUE_MAX] = "";
    const char *name = (*env)->GetStringUTFChars(env, jname, NULL);
    __system_property_get(name, value);
    (*env)->ReleaseStringUTFChars(env, jname, name);
    return (*env)->NewStringUTF(env, value);
}
