# Ideas worth borrowing from Anland Display Protocol V3: implementation plan

Status: implemented on this branch and verified with unit tests and in the x86_64 Android VM
(`scripts/vm.sh`); real-phone GPU checks (AFBC/UBWC modifier negotiation and X11 Vulkan `dma_buf`
scanout on Mali/Adreno) remain for device testing. See
[VULKAN-PERFORMANCE-AND-INPUT-LATENCY.md](VULKAN-PERFORMANCE-AND-INPUT-LATENCY.md) and
[GAMES-FEX-XWAYLAND.md](GAMES-FEX-XWAYLAND.md).
Target: `dev.omalauncher`, across `app/src/main/cpp/wlbridge.c`, `wayland/`, `xwayland/`,
`scripts/mesa/wsi-layer/omalauncher_wsi.c`, `LinuxWindowActivity.kt`, and `assets/fex/`.
Goal: bring the three capabilities where the Anland ecosystem (`SuperTurtleDev/anland`,
`lfdevs/anland-termux`) currently goes further than Omalauncher — **compressed DRM format modifiers
(AFBC / UBWC)**, **zero-copy X11/Xwayland Vulkan swapchains**, and **stylus/tablet input
(`zwp_tablet_v2`)** — natively into Omalauncher's per-window compositor without adopting Anland's
single-desktop protocol or running a nested guest compositor.

---

## Decisions (what NOT to adopt from Anland V3)

1. **No nested guest compositor (`backend-anland` for KWin/Weston) and no single-desktop container:**
   Anland connects one Android surface (`libdisplay_consumer`) to one fullscreen guest compositor
   (`libdisplay_producer`). Omalauncher *is* the Wayland compositor and rootless Xwayland WM: each
   Linux window opens as its own Android task with its own Recents card, per-app orientation/float/game
   settings, and zero intermediate GPU composition pass (`client -> ASurfaceControl -> SurfaceFlinger`).
2. **No rendezvous daemon or `eventfd` + `shm` index + `SOCK_STREAM` framing:**
   Omalauncher owns the PRoot process tree and `$XDG_RUNTIME_DIR` directly. Per-frame `SYNC_FD`
   acquire/release fences already require `sendmsg`/`recvmsg` (`SCM_RIGHTS`), which `eventfd` cannot
   carry, and `$XDG_RUNTIME_DIR/omalauncher-wsi` uses `SOCK_SEQPACKET`, avoiding Anland V3's
   variable-length `SOCK_STREAM` desynchronization hazard (`handle_unhandled_event()`).
3. **No custom clipboard wire channel:**
   Anland V3's main protocol addition is bidirectional raw-text clipboard packets. Omalauncher already
   implements bidirectional Wayland `wl_data_device_manager` sync with `ClipboardManager` in
   `wayland/Clipboard.kt`, including Binder 256 KB protection and Android image-URI-to-guest-file
   bridging (`GuestImages`).

---

## Repository guardrails

- **Two builds (`foss` vs `play`):** None of the NDK / Android APIs below (`dlopen("libvulkan.so")`,
  `AHardwareBuffer`, `ASurfaceControl`, `MotionEvent.TOOL_TYPE_STYLUS`) require manifest permissions;
  behavior stays identical in `foss` and `play`.
- **Keep `libwlbridge.so` loadable without Vulkan (`app/src/main/cpp/CMakeLists.txt`):**
  `wlbridge` links only `android` and `log`. Emulators (`scripts/vm.sh`) and phones without Vulkan must
  still load `libwlbridge.so`. Load `libvulkan.so` lazily via `dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL)`
  and fall back to linear `AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN` whenever Vulkan or modifier queries
  are unavailable.
- **FEX Wayland thunk safety (`assets/fex/0003-wayland-thunk-ff-and-list-helpers.patch`):**
  Never advertise a Wayland global that x86 thunked clients bind if it emits an event signature
  missing from FEX's `ThunkLibs/libwayland-client/{Guest,Host}.cpp` (see `GAMES-FEX-XWAYLAND.md`).
- **Mesa bundle rebuild (`linux/GpuDrivers.kt`, `linux/Gpu.kt`):**
  Any change to `scripts/mesa/wsi-layer/omalauncher_wsi.c` requires rebuilding
  `assets/mesa-zink/mesa-zink.tar.xz` via `scripts/mesa/build-aarch64.sh` and updating
  `GpuDrivers.MESA_ZINK_TAR_SHA256` so `Gpu.recheck()` updates existing installs automatically.
- **Comment policy & verification:**
  All `.kt`, `.c`, `.h`, `.sh`, and `.py` edits (including `scripts/mesa/wsi-layer/omalauncher_wsi.c`)
  are checked by `CommentPolicyTest`. Run `./gradlew :owl:test :app:testFossDebugUnitTest :owl:owlJar`,
  `./gradlew :app:assembleFossDebug :app:lintFossDebug :app:lintPlayDebug`, and
  `./scripts/sanitize-c.sh`. On a device, test only in `OMALAUNCHER_PKG=dev.omalauncher.dev`.

---

## M1: Compressed DRM format modifiers (`AFBC` / `UBWC`) and `ASurfaceControl` popup overlay plane

### Why this matters

Anland's `buf_info` negotiates `{ stride, width, height, format, uint64_t modifier, offset }`, keeping
vendor GPU tiling and lossless compression active across the Android–Linux boundary. Today:

- `wlbridge.c` (`wsiCreate`) always passes `AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN`, forcing Android
  Gralloc to allocate linear (`DRM_FORMAT_MOD_LINEAR = 0`) buffers so `windowBlitBuffer` can CPU-lock
  the `AHardwareBuffer` whenever a `wl_shm` popup or subsurface sits above the Vulkan surface.
- `omalauncher_wsi.c` (`import_image`) hardcodes `.drmFormatModifier = 0`,
  `.drmFormatModifierPlaneCount = 1`, `.offset = 0`.
- At `2712×1220` (3.31 MP), games on Mali-G720 and Adreno are GPU/memory-bandwidth-bound. Linear
  scanout disables **AFBC** (Mali) and **UBWC** (Adreno), increasing external DRAM traffic on every
  render pass and DPU scanout cycle.

### 1. Replace `windowBlitBuffer` popup fallback with an `"overlay"` `ASurfaceControl` plane

Eliminates the need for `CPU_READ_OFTEN` on the primary WSI swapchain when popups/menus appear over a
Vulkan window:

- **`wayland/WindowRenderer.kt` & `app/src/main/cpp/wlbridge.c`:**
  - Currently `WindowRenderer.frame()` promotes a `WsiFrame` to `win->plane` (`"vulkan"`, `Z = +1`)
    *only* when it is the topmost layer (`images.lastOrNull()?.takeIf { !translucent }`); as soon as an
    X11/Wayland popup or tooltip opens above the game, `top` becomes `null` and the game's `WsiFrame`
    drops onto CPU `windowBlitBuffer`.
  - Instead, when `!translucent` and the base opaque layer is a `WsiFrame` (`layers[0]` covers the
    content rect and no other `WsiFrame` sits above it):
    1. Keep presenting that base `WsiFrame` zero-copy on `win->plane` (`"vulkan"`, `Z = +1`).
    2. While `layers.size > 1` (popups or `wl_shm` overlay subsurfaces exist above `layers[0]`):
       - Allocate a single double-buffered translucent `AHardwareBuffer` pair (`win->overlay`,
         `AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM`,
         `USAGE_CPU_WRITE_OFTEN | USAGE_GPU_SAMPLED_IMAGE | USAGE_COMPOSER_OVERLAY`) and a second child
         `ASurfaceControl` `"overlay"` at `Z = +2` (`ASURFACE_TRANSACTION_TRANSPARENCY_TRANSLUCENT`).
       - Clear only the dirty union of the upper layers to `0x00000000`, blit `layers[1..last]` with
         premultiplied alpha, unlock (`fence`), and commit on `"overlay"` in the same
         `ASurfaceTransaction` as `"vulkan"`.
    3. As soon as `layers.size == 1` again (popup closes), hide and release `"overlay"` + its buffers
       so normal gameplay has zero translucent HWC overlay plane.
  - Keep `windowBlitBuffer` only as a fallback for linear (`modifier == 0`) swapchains inside
    translucent windows or rare multi-WSI-subsurface stacks.

### 2. Host `AHardwareBuffer` modifier & multi-plane layout discovery (`wlbridge.c`)

AFBC and UBWC modifiers frequently use **2 memory planes** inside a single `dma_buf` FD (plane 0 for
compressed blocks, plane 1 at a non-zero byte `offset` with its own `rowPitch` for the compression
header). Passing only `stride` and `offset = 0` fails `vkCreateImage` on compressed modifiers.

- In `wlbridge.c`, add a lazy host Vulkan prober (`struct HostVk`, initialized once under a mutex via
  `dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL)` + `vkGetInstanceProcAddr`):
  - Enable device extensions `VK_ANDROID_external_memory_android_hardware_buffer`,
    `VK_EXT_image_drm_format_modifier`, `VK_KHR_external_memory`, and `VK_EXT_queue_family_foreign`
    (all standard on Android 10+ Vulkan hardware drivers).
  - Given an `AHardwareBuffer *ahb` allocated **without** `AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN`
    (`USAGE_GPU_FRAMEBUFFER | USAGE_GPU_SAMPLED_IMAGE | USAGE_COMPOSER_OVERLAY`):
    1. Call `vkGetAndroidHardwareBufferPropertiesANDROID(dev, ahb, &ahbProps)` (with
       `VkAndroidHardwareBufferFormatPropertiesANDROID` chained) to confirm valid Vulkan import.
    2. Create a temporary `VkImage` chained with `VkExternalMemoryImageCreateInfo`
       (`VK_EXTERNAL_MEMORY_HANDLE_TYPE_ANDROID_HARDWARE_BUFFER_BIT_ANDROID`) and
       `VkExternalFormatANDROID` / `format`, import & bind `ahb` via
       `VkImportAndroidHardwareBufferInfoANDROID` (does not copy pixels; only inspects metadata).
    3. Query `vkGetImageDrmFormatModifierPropertiesEXT(dev, image, &modProps)` to obtain
       `uint64_t drmFormatModifier`.
    4. Look up `planeCount` (1..4) for `drmFormatModifier` from `VkDrmFormatModifierPropertiesListEXT`
       on `vkGetPhysicalDeviceFormatProperties2`, and query `vkGetImageSubresourceLayout` for each
       `VK_IMAGE_ASPECT_MEMORY_PLANE_0_BIT_EXT << p` to record `offset[p]` and `rowPitch[p]`.
    5. Destroy the temporary host `VkImage` and `VkDeviceMemory` (`AHardwareBuffer` stays alive).

### 3. Wire handshake & automatic linear fallback (`wlbridge.c`, `Wsi.kt`, `omalauncher_wsi.c`)

Keep backward compatibility with older `libVkLayer_omalauncher_wsi.so` builds by introducing
`OP_CREATE_V2 = 5` (leaving `OP_CREATE = 1` intact):

- **Client $\to$ Launcher (`OP_CREATE_V2`):**
  ```c
  #define MAX_MODIFIERS 16
  #define MAX_PLANES 4

  struct wsi_create_req {
      uint32_t magic;          // WSI_MAGIC
      uint32_t op;             // OP_CREATE_V2 (5)
      uint32_t target_id;      // wl_surface object id (or X11 XID when flags & WSI_TARGET_X11)
      uint32_t width, height;
      uint32_t count;
      uint32_t flags;          // bit 0: mailbox, bit 1: target is X11 XID (M2)
      uint32_t vk_format;      // VkFormat (R8G8B8A8_UNORM / SRGB / B8G8R8A8_*)
      uint32_t modifier_count; // 0..MAX_MODIFIERS supported by guest PanVK/Turnip
      uint64_t modifiers[MAX_MODIFIERS];
  };
  ```
  - In `omalauncher_wsi.c` (`open_swapchain`): query `vkGetPhysicalDeviceFormatProperties2` +
    `VkDrmFormatModifierPropertiesListEXT` on the guest driver. Collect up to `MAX_MODIFIERS`
    modifiers whose `drmFormatModifierTilingFeatures` include
    `VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT` (and `SAMPLED_IMAGE_BIT` if requested in
    `info->imageUsage`).
- **Launcher $\to$ Client (`OP_CREATE_V2` reply + `dma_buf` FDs in `SCM_RIGHTS`):**
  ```c
  struct wsi_create_resp {
      uint32_t magic;          // WSI_MAGIC
      uint32_t op;             // OP_CREATE_V2 (5)
      uint32_t count;          // 0 on failure
      uint32_t flags;          // WSI_TELLS_SHOWN
      uint32_t plane_count;    // 1..MAX_PLANES
      uint32_t ahb_format;
      uint64_t modifier;       // negotiated modifier (0 = DRM_FORMAT_MOD_LINEAR)
      uint32_t offsets[MAX_PLANES];
      uint32_t pitches[MAX_PLANES];
  };
  ```
  - **Negotiation rule in `wlbridge.c`:**
    1. If `HostVk` is available and `req.modifier_count > 0`, first try allocating `AHardwareBuffer`
       **without** `CPU_READ_OFTEN`, inspect its `(modifier, plane_count, offsets, pitches)`, and check
       whether `modifier` appears in `req.modifiers[]`.
    2. If it matches, allocate the remaining swapchain buffers with the same usage, verify all buffers
       report the same `(modifier, offsets, pitches)` and `buffer_dmabuf()` succeeds for the full
       backing allocation size (`ahbProps.allocationSize`), and return them!
    3. Otherwise (no match, `HostVk` missing, or guest driver fails `import_image`), release the test
       buffer and allocate with `CPU_READ_OFTEN` (`modifier = 0`, `plane_count = 1`, `offsets[0] = 0`,
       `pitches[0] = made.stride * 4`) — guaranteed to work everywhere today's layer works.
  - Also allow `VK_FORMAT_B8G8R8A8_UNORM` / `VK_FORMAT_B8G8R8A8_SRGB` in `omalauncher_wsi.c`
    (`showable()`) when `AHardwareBuffer_isSupported` accepts `AHARDWAREBUFFER_FORMAT_B8G8R8A8_UNORM`
    (`5`) on the phone, saving BGRA$\leftrightarrow$RGBA format adaptation in DXVK/Wine titles that
    prefer `B8G8R8A8`.

---

## M2: Zero-copy X11 / Xwayland Vulkan (`vkCreateXcbSurfaceKHR` & `vkCreateXlibSurfaceKHR`)

### Why this matters

In Anland, running a full KWin/Weston compositor gives Xwayland apps hardware presentation via DRI3.
In Omalauncher, Xwayland runs rootless without DRI3, and `omalauncher_wsi.c` currently hooks only
`vkCreateWaylandSurfaceKHR` (`VULKAN-PERFORMANCE-AND-INPUT-LATENCY.md` M10: *"X11 surfaces pass
through"*). As a result, any Vulkan app or Wine/Proton game running on X11 (`DISPLAY=:0`, `winex11.drv`
+ DXVK/VKD3D-Proton, Steam Linux games defaulting to X11) falls back to `MESA_VK_WSI_DEBUG=sw` (`wl_shm`
4-copy software presentation through Xwayland).

Because FEX thunks host Vulkan (`libvulkan.so.1`) for both Wayland and X11 Vulkan extensions, hooking
Xcb and Xlib `VkSurfaceKHR` creation in `omalauncher_wsi.c` puts X11 Vulkan apps directly onto the
same `ASurfaceControl` zero-copy hardware plane — **bypassing Xwayland's pixel path completely** with
zero DRI3 or Mesa X11 patches.

### 1. Resolving an X11 `Window` XID to an Omalauncher `Surface` (`XwaylandShell.kt`, `Xwm.kt`, `Wsi.kt`)

- **Important PID difference from Wayland:** For a native Wayland client, `Native.peerPid(fd)` on the
  WSI socket equals `Surface.client.pid`. For an X11 client, the Wayland `Surface` belongs to the
  `Xwayland` process, **not** to the X11 game's PID! Lookup must therefore go through `Xwm`'s X11
  window table by XID (`uint32_t`), never by `peerPid`.
- **`wayland/XwaylandShell.kt` (`XwaylandHooks`):**
  - Add `fun surfaceOf(windowId: Int): Surface?`.
- **`xwayland/Xwm.kt`:**
  - On `XWindow`, store `var surface: Surface? = null` when `attachToplevel` or `attachPopup` consumes
    `window.serial` from `surfaces` (clearing `window.surface = null` in `forget(window)`).
  - Implement:
    ```kotlin
    override fun surfaceOf(windowId: Int): Surface? =
        synchronized(server) { windows[windowId]?.surface?.takeUnless { it.destroyed } }
    ```
- **`wayland/Wsi.kt` (`WsiServer.find`):**
  - When `flags & WSI_TARGET_X11 != 0`, poll `server.xwayland?.surfaceOf(targetId)` across the same
    `SURFACE_WAIT_MS` (`1000 ms`, `10 ms` step) window used for Wayland surfaces (covering the short
    gap between `XMapWindow` in the X11 client and `WL_SURFACE_SERIAL` arriving at `Xwm` from rootless
    Xwayland).

### 2. Hooking Xcb and Xlib surfaces in `omalauncher_wsi.c` without X11 linker dependencies

`libVkLayer_omalauncher_wsi.so` links only `-lwayland-client` (`scripts/mesa/build-aarch64.sh` line
131) and **must not** link `libX11.so` or `libxcb.so` (so pure Wayland processes never pull X11
libraries into memory):

- Define the two fixed Vulkan ABI structs inline in `omalauncher_wsi.c`:
  ```c
  #define VK_STRUCTURE_TYPE_XLIB_SURFACE_CREATE_INFO_KHR ((VkStructureType) 1000004000)
  #define VK_STRUCTURE_TYPE_XCB_SURFACE_CREATE_INFO_KHR  ((VkStructureType) 1000005000)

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
  ```
- Extend `struct surface` in `omalauncher_wsi.c`:
  ```c
  struct surface {
      VkSurfaceKHR handle;
      struct wl_display *display; // NULL for X11 surfaces
      struct wl_surface *surface; // NULL for X11 surfaces
      uint32_t xid;               // non-zero for X11 surfaces
  };
  ```
- Add `CreateXcbSurfaceKHR` and `CreateXlibSurfaceKHR` to `INSTANCE_FUNCTIONS` and `hooks[]`:
  - Call the next layer/ICD's `CreateXcbSurfaceKHR` / `CreateXlibSurfaceKHR` first (so fallback
    `d->CreateSwapchainKHR` and `GetPhysicalDeviceSurfaceCapabilitiesKHR` continue to work against the
    real X11 `VkSurfaceKHR`).
  - Record `{ *surface, NULL, NULL, (uint32_t) info->window }` in `surfaces[]`.
- In `open_swapchain` & `present_one`:
  - When `surface->xid != 0`: skip `wl_display_flush`, pass `target_id = surface->xid` with
    `WSI_TARGET_X11` set in `flags`, and in `present_one` skip `wl_surface_commit` /
    `wl_display_flush` when `s->surface == NULL` (`WsiServer.present()` already marks
    `toplevel.drew()` and triggers `renderer.requestFrame()` directly!).
  - If `Xwm` has not mapped `xid` (e.g. an offscreen/unmapped dummy X11 window some engines probe at
    startup), `open_swapchain` fails cleanly after timeout (or use a fast `200 ms` timeout for X11
    surfaces) and falls back to `d->CreateSwapchainKHR` without breaking app startup.

### Note on `zwp_linux_dmabuf_v1` for non-Vulkan clients (evaluated, deferred)

- Unlike Vulkan apps (which import `AHardwareBuffer` FDs allocated by the launcher), Wayland
  `zwp_linux_dmabuf_v1` requires the **guest client** to allocate `dma_buf`s itself (typically via GBM
  on `/dev/dri/renderD128` or `/dev/dma_heap/*`). Under unprivileged Android PRoot, `/dev/dri` does not
  exist and `/dev/dma_heap/*` returns `EACCES` (`GAMES-FEX-XWAYLAND.md`). Only Vulkan
  `VK_EXT_external_memory_dma_buf` on PanVK-kbase / Turnip-KGSL can export `dma_buf`s in the guest,
  and Vulkan + OpenGL (via Zink Kopper $\to$ Vulkan WSI) already go through `omalauncher_wsi.c`!
- In addition, advertising `zwp_linux_dmabuf_v1` to x86 processes under FEX would fail in
  `ThunkLibs/libwayland-client` unless `zwp_linux_dmabuf_v1` / `zwp_linux_dmabuf_feedback_v1` listener
  signatures (`"uuuu"`, `"nh"`, etc.) were patched into FEX first. Keep `omalauncher_wsi` as the single
  zero-copy path unless a native ARM64 non-Vulkan `dma_buf` exporter (such as a future guest V4L2/Vulkan
  video decoder) specifically requires `zwp_linux_dmabuf_v1`.

---

## M3: Stylus / pen tablet input (`zwp_tablet_manager_v2`)

### Why this matters

Anland translates Android stylus/pen `MotionEvent`s (position, pressure, tilt, hover proximity, barrel
buttons, eraser tool) for creative Linux apps (Krita, GIMP, Inkscape, Xournal++, Blender). On Galaxy
Tab / S-Pen Ultra phones, Pixel Tablet, and Lenovo/Xiaomi tablets, Android reports rich stylus axes on
`MotionEvent`, while Omalauncher currently routes all touches/styluses as plain `wl_touch` or
`wl_pointer` without pressure, tilt, or eraser identity.

### 1. FEX Wayland thunk compatibility check & gate (`assets/fex/`, `WaylandServer.kt`)

Before advertising `zwp_tablet_manager_v2` in `WaylandServer.globals`, audit every event signature in
`tablet-v2.xml` against FEX's `ThunkLibs/libwayland-client/{Guest,Host}.cpp` (SDL2/SDL3 and GTK/Qt x86
apps bind `zwp_tablet_manager_v2` automatically when present):

- `zwp_tablet_seat_v2` emits server-created objects: `tablet_added(id: new_id)`,
  `tool_added(id: new_id)`, `pad_added(id: new_id)` (signature `"n"`).
- `zwp_tablet_v2` emits: `name("s")`, `id("uu")`, `path("s")`, `done("")`, `removed("")`.
- `zwp_tablet_tool_v2` emits: `type("u")`, `hardware_serial("uu")`, `hardware_id_wacom("uu")`,
  `capability("u")`, `done("")`, `removed("")`, `proximity_in("uoo")`, `proximity_out("")`,
  `down("u")`, `up("")`, `motion("ff")`, `pressure("u")`, `distance("u")`, `tilt("ff")`,
  `rotation("f")`, `slider("i")`, `wheel("fi")`, `button("uuu")`, `frame("u")`.
- **Action required:**
  1. Check `Guest.cpp` / `Host.cpp` in FEX for `"n"` (on non-`wl_data_device` interfaces), `"uoo"`,
     `"fi"`, and `"uuu"`.
  2. Add any missing listener trampolines (and server-side `new_id` proxy creation handling if FEX
     hardcodes `wl_data_offer_interface` for `"n"`) to
     `app/src/main/assets/fex/0003-wayland-thunk-ff-and-list-helpers.patch`, writing stamp
     `/usr/local/share/omalauncher/fex-thunk-tablet-v2` in `assets/fex/install.sh`.
  3. Gate `Global("zwp_tablet_manager_v2", 1, ::TabletManagerResource) { offersTablet() }` in
     `WaylandServer.kt` on `!fexInstalled || File(proot.hostFile("/usr/local/share/omalauncher/fex-thunk-tablet-v2")).exists()`,
     matching how `offersPointerCapture()` gates `zwp_relative_pointer_manager_v1`.

### 2. Wayland `zwp_tablet_v2` server implementation (`wayland/Tablet.kt`, `wayland/Input.kt`)

- Create `app/src/main/kotlin/dev/omalauncher/wayland/Tablet.kt` implementing:
  - `zwp_tablet_manager_v2` (v1): request `0 = get_tablet_seat(tablet_seat: new_id, seat: obj)`,
    `1 = destroy`.
  - `zwp_tablet_seat_v2` (v1): lazily announce one virtual `zwp_tablet_v2` (`"Omalauncher Stylus"`)
    and up to two `zwp_tablet_tool_v2` objects (`TYPE_PEN = 0x140`, `TYPE_ERASER = 0x141`) with
    capabilities `CAPABILITY_TILT (2)`, `CAPABILITY_PRESSURE (3)`, `CAPABILITY_DISTANCE (4)` the first
    time a stylus `MotionEvent` actually arrives (so non-stylus users incur zero extra Wayland objects
    on connect).
  - `zwp_tablet_tool_v2` (v1):
    - Request `0 = set_cursor(serial, surface?, hotspot_x, hotspot_y)` (wire into `CursorRole` just
      like `wl_pointer.set_cursor` so Krita/GIMP brush cursors render!), `1 = destroy`.
    - Map Android axes to Wayland wire values:
      - Coordinates `(x, y)` mapped through `WindowRenderer.hitTest(viewX, viewY)` into surface-local
        `wl_fixed_t`.
      - `pressure`: `(event.pressure.coerceIn(0f, 1f) * 65535f).roundToInt()` (`0..65535`).
      - `tilt`: convert Android `AXIS_TILT` (radians from perpendicular, `0..PI/2`) and
        `AXIS_ORIENTATION` (azimuth radians, `-PI..PI`) to `(tiltXDeg, tiltYDeg)`:
        `tiltX = atan(sin(orientation) * tan(tilt)) * 180 / PI`,
        `tiltY = -atan(cos(orientation) * tan(tilt)) * 180 / PI` in `wl_fixed_t` degrees.
      - `distance`: `(event.getAxisValue(MotionEvent.AXIS_DISTANCE).coerceIn(0f, 1f) * 65535f).roundToInt()`
        during hover (`ACTION_HOVER_MOVE`).
      - `button`: `MotionEvent.BUTTON_STYLUS_PRIMARY` $\to$ `BTN_STYLUS (0x14b)`,
        `MotionEvent.BUTTON_STYLUS_SECONDARY` $\to$ `BTN_STYLUS2 (0x14c)`.
      - Always terminate each event batch with `zwp_tablet_tool_v2.frame(timeMs)`.

### 3. Routing stylus events in `LinuxWindowActivity` / `WindowManager`

- When `event.getToolType(pointerIndex)` is `MotionEvent.TOOL_TYPE_STYLUS` or
  `MotionEvent.TOOL_TYPE_ERASER`:
  - If the target `Surface`'s `Client` has bound `zwp_tablet_seat_v2`: route `ACTION_HOVER_ENTER`,
    `ACTION_HOVER_MOVE`, `ACTION_HOVER_EXIT`, `ACTION_DOWN`, `ACTION_MOVE` (including historical
    batched samples `0 until event.historySize` for smooth ink strokes!), `ACTION_UP`, and
    `ACTION_CANCEL` to `Input.stylus*` instead of `wl_touch` / synthetic `TapClicks`.
  - If the client has **not** bound `zwp_tablet_seat_v2` (e.g. terminals, Wine/Xwayland apps without
    tablet support): keep existing pointer/touch fallback unchanged, with `BUTTON_STYLUS_PRIMARY`
    acting as right-click (`BTN_RIGHT`).

---

## Verification & test plan

1. **Unit tests (`app/src/test/kotlin/dev/omalauncher/wayland/`):**
   - `WsiX11LookupTest`: `Xwm` maps an X11 window (`WL_SURFACE_SERIAL` + `MapRequest`), `WsiServer`
     resolves its XID to the `Xwayland` `Surface`, and unmapping drops the association cleanly.
   - `TabletProtocolTest`: stylus hover $\to$ down $\to$ historical move with pressure & tilt $\to$
     barrel button $\to$ up $\to$ proximity_out emits valid `zwp_tablet_v2` / `zwp_tablet_tool_v2`
     event sequences; clients that never bind `zwp_tablet_manager_v2` still receive fallback pointer
     events.
2. **Native sanitizer & lint checks:**
   - `./scripts/sanitize-c.sh`, `./gradlew :owl:test :app:testFossDebugUnitTest :owl:owlJar`,
     `./gradlew :app:assembleFossDebug :app:lintFossDebug :app:lintPlayDebug`.
3. **On-device benchmarks (`OMALAUNCHER_PKG=dev.omalauncher.dev`):**
   - **M1 (AFBC / UBWC + popup overlay):**
     - `adb logcat -s wsi wlbridge` confirms non-zero `modifier` negotiated on Mali-G720 (AFBC) and/or
       Adreno 6xx/7xx (UBWC), with automatic linear fallback when forced off.
     - Compare Rocket League / `vkcube-wayland` FPS and SoC power/DRAM bandwidth at `2712×1220` before
       and after compressed modifiers.
     - Open a popup/dropdown over an active Vulkan window: verify `"overlay"` `ASurfaceControl` renders
       crisply above `"vulkan"` without CPU-locking the game's `AHardwareBuffer`, and detaches with
       zero FD leaks when closed (`ls /proc/<launcher_pid>/fd | wc -l`).
   - **M2 (X11 Vulkan zero-copy):**
     - Run `vkcube` (X11/Xcb, `DISPLAY=:0`) and a Wine `winex11.drv` + DXVK game: confirm `adb logcat -s wsi`
       logs active swapchain creation for the X11 window, compositor CPU `storeCopy`/`windowBlit` stays
       at `0%`, and `scripts/latency/measure.py` matches Wayland WSI latency.
   - **M3 (Stylus):**
     - Test with an active stylus (or `adb shell input stylus` / `uinput` pen injection) in Krita /
       Xournal++ on Wayland: pressure varies stroke width, tilt/eraser switches tool, hover shows brush
       cursor, and x86 FEX apps start cleanly with `zwp_tablet_manager_v2` advertised.

---

## Implementation status (2026-12-27)

- **M1:** Implemented `OP_CREATE_V2` (`WsiCreateReq` / `WsiCreateResp`, up to 16 modifiers and 4
  planes) in `wlbridge.c`, `Wsi.kt`, `Native.kt`, and `omalauncher_wsi.c`; lazy `dlopen("libvulkan.so")`
  host `AHardwareBuffer` modifier inspection (`HostVk`) with automatic linear fallback; and a
  refcounted triple-buffered `"overlay"` `ASurfaceControl` plane (`Z = 2`) in `wlbridge.c` and
  `WindowRenderer.kt` so popups/subsurfaces render above `"vulkan"` (`Z = 1`) without CPU-locking
  the WSI swapchain. Repacked `assets/mesa-zink/mesa-zink.tar.xz` with the updated arm64
  `libVkLayer_omalauncher_wsi.so` and bumped `GpuDrivers.MESA_ZINK_TAR_SHA256`.
- **M2:** Implemented `XwaylandHooks.surfaceOf` / `isUnmapped` in `XwaylandShell.kt` and `Xwm.kt`,
  `WsiServer.findX11` (`WSI_FLAG_X11`) in `Wsi.kt`, `Surface.attachExternalWsi` / `detachExternalWsi`
  and auto-mapping on first `Surface.presented` in `Compositor.kt`, and `vkCreateXcbSurfaceKHR` /
  `vkCreateXlibSurfaceKHR` hooks (with RGBA fallback formats when X11 visual formats are BGRA-only)
  in `omalauncher_wsi.c`.
- **M3:** Implemented `zwp_tablet_manager_v2` (`wayland/Tablet.kt`, `Input.kt`, `WindowCursor.kt`,
  `WindowManager.kt`, `LinuxWindowActivity.kt` `StylusOverlayView`), with per-client `Global.offered`
  gating via `isFexProcess(client.pid)` (`linux/Fex.kt`, `Runtime.kt`) so native clients always
  receive `zwp_tablet_manager_v2` while FEX x86 processes never see it.
- **VM & unit verification:** `OverlayBoundsTest`, `WsiX11Test`, `TabletProtocolTest`, `FexProcessTest`,
  `GpuTest`, `CommentPolicyTest`, `UiImportTest`, `BackupContentsTest`, `:owl:test`, `:owl:owlJar`,
  `:app:assembleFossDebug` (`arm64-v8a` & `x86_64`), `:app:lintFossDebug`, and `:app:lintPlayDebug`
  pass (full `:app:testFossDebugUnitTest` has only the 4 pre-existing `MeshNativeTest` failures).
  In the x86_64 Android VM (`emulator-5554`): `OP_CREATE_V2` negotiated cleanly and fell back to
  linear on Goldfish gralloc; `Xwm` resolved a mapped X11 window XID to its Xwayland `Surface` and
  fast-failed an unmapped X11 window in 153 ms; `uinput` stylus hover, down, pressure, tilt
  (`(19.6, -14.7)` deg from `ABS_TILT_X=20, ABS_TILT_Y=-15`), barrel button (`0x14b`), up, and eraser
  (`0x141`) switch all passed end-to-end; and normal finger taps passed through `StylusOverlayView`.

### On the phone (Mali-G720, 2026-12-27)

- The first repack of `mesa-zink.tar.xz` had a layer built with clang and LLD instead of the pinned
  Ubuntu GCC. With it, Rocket League (ARM64 Proton, Wine Wayland) hit a GPU `DEVICE_RESET` after about
  3 minutes, twice, and the clang build was blamed. The pinned GCC build crashed the same way later that
  day, so the compiler was probably not the cause. The likely one is older than this plan: PanVK imported
  the launcher's buffers as system-coherent, which the GPU reported as `GPU_SHAREABILITY_FAULT` and which
  also left holes in MangoHud. `PANVK_KBASE_IMPORT_CLEAR=0x400` fixed the holes, and three runs with it
  didn't crash. Still build the layer only as `scripts/mesa/build-aarch64.sh` does.
- M1: the phone's Android Vulkan driver lacks `VK_EXT_image_drm_format_modifier`, so swapchains are
  always linear there; compressed modifiers are untested on real hardware. An X11 popup drawn over
  `vkcube` showed and disappeared correctly.
- M2: `vkcube --wsi xcb` presents through the layer at full screen. Rocket League on
  `winex11.drv` ran, but not through the layer: its Vulkan window was not one the launcher knew
  (`no mapped x11 window`), probably because Wine draws into a window inside the game's own. `Xwm` now
  looks for the window around it and uses that one when the inner window fills it exactly; otherwise the
  driver's own swapchain is still used. With that, Rocket League on X11 goes through the
  layer at 2712x1220 (about 50 FPS at the title screen).
- M3: `adb shell input stylus` reaches a GTK client as a pen with pressure, and fingers stay touches.
  A real pen, tilt, eraser and the FEX gating are untested on the phone.
