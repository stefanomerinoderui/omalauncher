// SPDX-License-Identifier: MIT
#define VK_USE_PLATFORM_WAYLAND_KHR
#include <poll.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <vulkan/vulkan.h>
#include <wayland-client.h>

#include "xdg-shell.h"

#define SLOTS 8
#define CHECK(call)                                                  \
    do {                                                             \
        VkResult failed = (call);                                    \
        if (failed < 0) {                                            \
            fprintf(stderr, "line %d: VkResult %d\n", __LINE__, failed); \
            exit(1);                                                 \
        }                                                            \
    } while (0)

static struct wl_compositor *compositor;
static struct xdg_wm_base *wm_base;
static int width = 610, height = 1200, pressed, configured;
static long long pressed_at;

static VkDevice device;
static VkQueue queue;
static VkSwapchainKHR swapchain;
static VkImage images[SLOTS];
static VkCommandBuffer commands[SLOTS];
static VkSemaphore acquired[SLOTS], rendered[SLOTS];
static VkFence fences[SLOTS];
static long long acquire_waited;

static long long now(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec * 1000000000LL + t.tv_nsec;
}

static void press(void) {
    if (!pressed) pressed_at = now();
    pressed = 1;
}

static void pointer_enter(void *d, struct wl_pointer *p, uint32_t serial, struct wl_surface *s, wl_fixed_t x, wl_fixed_t y) {}
static void pointer_leave(void *d, struct wl_pointer *p, uint32_t serial, struct wl_surface *s) {}
static void pointer_motion(void *d, struct wl_pointer *p, uint32_t time, wl_fixed_t x, wl_fixed_t y) {}
static void pointer_axis(void *d, struct wl_pointer *p, uint32_t time, uint32_t axis, wl_fixed_t value) {}
static void pointer_button(void *d, struct wl_pointer *p, uint32_t serial, uint32_t time, uint32_t button, uint32_t state) {
    if (state) press();
}
static const struct wl_pointer_listener pointer_listener = {pointer_enter, pointer_leave, pointer_motion, pointer_button,
                                                            pointer_axis};

static void seat_capabilities(void *d, struct wl_seat *seat, uint32_t capabilities) {
    static int listening;
    if ((capabilities & WL_SEAT_CAPABILITY_POINTER) && !listening++) {
        wl_pointer_add_listener(wl_seat_get_pointer(seat), &pointer_listener, NULL);
    }
}
static void seat_name(void *d, struct wl_seat *seat, const char *name) {}
static const struct wl_seat_listener seat_listener = {seat_capabilities, seat_name};

static void ping(void *d, struct xdg_wm_base *base, uint32_t serial) { xdg_wm_base_pong(base, serial); }
static const struct xdg_wm_base_listener wm_base_listener = {ping};

static void global(void *d, struct wl_registry *registry, uint32_t name, const char *interface, uint32_t version) {
    if (!strcmp(interface, "wl_compositor")) compositor = wl_registry_bind(registry, name, &wl_compositor_interface, 4);
    if (!strcmp(interface, "xdg_wm_base")) {
        wm_base = wl_registry_bind(registry, name, &xdg_wm_base_interface, 1);
        xdg_wm_base_add_listener(wm_base, &wm_base_listener, NULL);
    }
    if (!strcmp(interface, "wl_seat")) {
        wl_seat_add_listener(wl_registry_bind(registry, name, &wl_seat_interface, 1), &seat_listener, NULL);
    }
}
static void global_removed(void *d, struct wl_registry *registry, uint32_t name) {}
static const struct wl_registry_listener registry_listener = {global, global_removed};

static void surface_configure(void *d, struct xdg_surface *surface, uint32_t serial) {
    xdg_surface_ack_configure(surface, serial);
    configured = 1;
}
static const struct xdg_surface_listener surface_listener = {surface_configure};

static void toplevel_configure(void *d, struct xdg_toplevel *toplevel, int32_t w, int32_t h, struct wl_array *states) {
    if (w && h && !configured) {
        width = w;
        height = h;
    }
}
static void toplevel_close(void *d, struct xdg_toplevel *toplevel) { exit(0); }
static const struct xdg_toplevel_listener toplevel_listener = {toplevel_configure, toplevel_close};

static void transition(VkCommandBuffer command, VkImage image, VkImageLayout from, VkImageLayout to) {
    VkImageMemoryBarrier barrier = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
        .srcAccessMask = from == VK_IMAGE_LAYOUT_UNDEFINED ? 0 : VK_ACCESS_TRANSFER_WRITE_BIT,
        .dstAccessMask = to == VK_IMAGE_LAYOUT_PRESENT_SRC_KHR ? 0 : VK_ACCESS_TRANSFER_WRITE_BIT,
        .oldLayout = from,
        .newLayout = to,
        .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
        .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
        .image = image,
        .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1},
    };
    vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, 0, NULL, 0, NULL, 1,
                         &barrier);
}

static long long draw(int colour) {
    static int drawn;
    int slot = drawn++ % 3;
    uint32_t index;
    CHECK(vkWaitForFences(device, 1, &fences[slot], 1, UINT64_MAX));
    vkResetFences(device, 1, &fences[slot]);
    long long start = now();
    CHECK(vkAcquireNextImageKHR(device, swapchain, UINT64_MAX, acquired[slot], VK_NULL_HANDLE, &index));
    acquire_waited += now() - start;

    VkCommandBufferBeginInfo begin = {.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
    vkBeginCommandBuffer(commands[slot], &begin);
    transition(commands[slot], images[index], VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
    VkClearColorValue clear = {{colour ? 1.f : 0.f, 0.2f, colour ? 0.f : 1.f, 1.f}};
    VkImageSubresourceRange range = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    vkCmdClearColorImage(commands[slot], images[index], VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, &clear, 1, &range);
    transition(commands[slot], images[index], VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_PRESENT_SRC_KHR);
    vkEndCommandBuffer(commands[slot]);

    VkPipelineStageFlags stage = VK_PIPELINE_STAGE_TRANSFER_BIT;
    VkSubmitInfo submit = {VK_STRUCTURE_TYPE_SUBMIT_INFO, NULL, 1, &acquired[slot], &stage, 1, &commands[slot], 1,
                           &rendered[index]};
    CHECK(vkQueueSubmit(queue, 1, &submit, fences[slot]));
    VkPresentInfoKHR present = {VK_STRUCTURE_TYPE_PRESENT_INFO_KHR, NULL, 1, &rendered[index], 1, &swapchain, &index};
    CHECK(vkQueuePresentKHR(queue, &present));
    return start;
}

static void pump(struct wl_display *display, int wait_ms) {
    wl_display_flush(display);
    while (wl_display_prepare_read(display)) wl_display_dispatch_pending(display);
    struct pollfd in = {wl_display_get_fd(display), POLLIN, 0};
    if (poll(&in, 1, wait_ms) > 0) wl_display_read_events(display);
    else wl_display_cancel_read(display);
    wl_display_dispatch_pending(display);
}

static void linger(struct wl_display *display, int seconds) {
    for (long long start = now(); now() - start < seconds * 1000000000LL;) pump(display, 100);
}

static void set_up_vulkan(struct wl_display *display, struct wl_surface *wayland, VkPresentModeKHR mode) {
    const char *instance_extensions[] = {"VK_KHR_surface", "VK_KHR_wayland_surface"};
    const char *device_extensions[] = {"VK_KHR_swapchain"};
    VkApplicationInfo application = {.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO, .apiVersion = VK_API_VERSION_1_1};
    VkInstanceCreateInfo instance_info = {.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO,
                                          .pApplicationInfo = &application,
                                          .enabledExtensionCount = 2,
                                          .ppEnabledExtensionNames = instance_extensions};
    VkInstance instance;
    CHECK(vkCreateInstance(&instance_info, NULL, &instance));
    VkPhysicalDevice physical[SLOTS];
    uint32_t count = SLOTS;
    CHECK(vkEnumeratePhysicalDevices(instance, &count, physical));
    float priority = 1;
    VkDeviceQueueCreateInfo queue_info = {.sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO,
                                          .queueCount = 1,
                                          .pQueuePriorities = &priority};
    VkDeviceCreateInfo device_info = {.sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO,
                                      .queueCreateInfoCount = 1,
                                      .pQueueCreateInfos = &queue_info,
                                      .enabledExtensionCount = 1,
                                      .ppEnabledExtensionNames = device_extensions};
    CHECK(vkCreateDevice(physical[0], &device_info, NULL, &device));
    vkGetDeviceQueue(device, 0, 0, &queue);

    VkWaylandSurfaceCreateInfoKHR surface_info = {.sType = VK_STRUCTURE_TYPE_WAYLAND_SURFACE_CREATE_INFO_KHR,
                                                  .display = display,
                                                  .surface = wayland};
    VkSurfaceKHR surface;
    CHECK(vkCreateWaylandSurfaceKHR(instance, &surface_info, NULL, &surface));
    VkSwapchainCreateInfoKHR swapchain_info = {
        .sType = VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR,
        .surface = surface,
        .minImageCount = 3,
        .imageFormat = VK_FORMAT_R8G8B8A8_UNORM,
        .imageColorSpace = VK_COLOR_SPACE_SRGB_NONLINEAR_KHR,
        .imageExtent = {(uint32_t) width, (uint32_t) height},
        .imageArrayLayers = 1,
        .imageUsage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT,
        .preTransform = VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR,
        .compositeAlpha = VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR,
        .presentMode = mode,
        .clipped = 1,
    };
    CHECK(vkCreateSwapchainKHR(device, &swapchain_info, NULL, &swapchain));
    count = SLOTS;
    CHECK(vkGetSwapchainImagesKHR(device, swapchain, &count, images));

    VkCommandPoolCreateInfo pool_info = {.sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO,
                                         .flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT};
    VkCommandPool pool;
    CHECK(vkCreateCommandPool(device, &pool_info, NULL, &pool));
    VkCommandBufferAllocateInfo allocate = {.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO,
                                            .commandPool = pool,
                                            .commandBufferCount = SLOTS};
    CHECK(vkAllocateCommandBuffers(device, &allocate, commands));
    for (int i = 0; i < SLOTS; i++) {
        VkSemaphoreCreateInfo semaphore = {.sType = VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
        VkFenceCreateInfo fence = {.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO, .flags = VK_FENCE_CREATE_SIGNALED_BIT};
        CHECK(vkCreateSemaphore(device, &semaphore, NULL, &acquired[i]));
        CHECK(vkCreateSemaphore(device, &semaphore, NULL, &rendered[i]));
        CHECK(vkCreateFence(device, &fence, NULL, &fences[i]));
    }
}

int main(int argc, char **argv) {
    const char *mode = argc > 1 ? argv[1] : "input";
    int total = argc > 2 ? atoi(argv[2]) : 40;
    int mailbox = !strcmp(mode, "mailbox");
    setvbuf(stdout, NULL, _IOLBF, 0);

    struct wl_display *display = wl_display_connect(NULL);
    if (!display) return fprintf(stderr, "no Wayland display\n"), 1;
    wl_registry_add_listener(wl_display_get_registry(display), &registry_listener, NULL);
    wl_display_roundtrip(display);
    wl_display_roundtrip(display);
    struct wl_surface *wayland = wl_compositor_create_surface(compositor);
    struct xdg_surface *surface = xdg_wm_base_get_xdg_surface(wm_base, wayland);
    xdg_surface_add_listener(surface, &surface_listener, NULL);
    struct xdg_toplevel *toplevel = xdg_surface_get_toplevel(surface);
    xdg_toplevel_add_listener(toplevel, &toplevel_listener, NULL);
    xdg_toplevel_set_app_id(toplevel, "latency-client");
    wl_surface_commit(wayland);
    while (!configured) wl_display_dispatch(display);
    set_up_vulkan(display, wayland, mailbox ? VK_PRESENT_MODE_MAILBOX_KHR : VK_PRESENT_MODE_FIFO_KHR);

    if (mailbox) {
        long long start = now();
        for (int i = 0; i < total; i++) {
            draw(i & 1);
            pump(display, 0);
        }
        printf("mailbox %.0f frames/s, acquire %.2f ms\n", total * 1e9 / (now() - start), acquire_waited / 1e6 / total);
    } else if (!strcmp(mode, "stream")) {
        long long *started = calloc(total, sizeof *started);
        if (!started) return 1;
        for (int i = 0; i < total; i++) {
            started[i] = draw(i & 1);
            pump(display, 0);
        }
        vkQueueWaitIdle(queue);
        for (int i = 0; i < total; i++) printf("F %lld\n", started[i]);
        printf("end\n");
        linger(display, 8);
        free(started);
    } else {
        for (int i = 0; i < 3; i++) draw(0);
        printf("ready\n");
        int seen = 0;
        for (long long start = now(); seen < total && now() - start < 60000000000LL;) {
            pump(display, 100);
            if (!pressed) continue;
            pressed = 0;
            long long received = pressed_at;
            long long started = draw(++seen & 1);
            printf("E %lld %lld\n", received, started);
        }
        printf("end\n");
        linger(display, 8);
    }
    return 0;
}
