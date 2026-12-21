# Vulkan graphical performance and input latency: implementation plan

Status: proposed implementation plan, building on `compositor-game-compatibility` (see
[docs/plans/GAMES-FEX-XWAYLAND.md](GAMES-FEX-XWAYLAND.md)).
Target: `dev.omalauncher`, across `wayland/`, `cpp/wlbridge.c`, `ui/`, `linux/`, `assets/fex/`,
`patches/proot/` and a host Vulkan WSI implicit layer.
Goal: fix multi-subsurface corruption and leaks in WebKitGTK / Epic Games Launcher, cut Vulkan
input-to-photon latency by 50–110+ ms, eliminate redundant CPU copies, byte-swizzling and scalar
scaling on the `wl_shm` path, remove PRoot/FEX/shader-cache/zram bottlenecks, add per-window Game
Mode (`X-Omalauncher-Game`), and introduce zero-copy Vulkan presentation (`AHardwareBuffer` +
`VK_EXT_external_memory_dma_buf` + `ASurfaceTransaction`).

This document is ordered strictly in the sequence the milestones should be implemented:

1. **Phase 1 (M1–M4)**: Quick, high-impact bug fixes, input-latency reductions, `wl_shm` / DPU
   compositor optimizations, and relative pointer / mouse grab.
2. **Phase 2 (M5–M8)**: PRoot CPU pinning topology fix, `libfastpath.so` host retention for FEX,
   single-file Mesa shader cache, FEX build & TSO tuning, and per-window Game Mode + RAM relief.
3. **Phase 3 (M9–M12)**: Zero-copy host Vulkan WSI implicit layer (`VK_LAYER_OMALAUNCHER_wsi`)
   with `AHardwareBuffer` and `ASurfaceControl`, probe integration, and device validation.

---

## Repository guardrails every milestone must follow

Before changing any file below, keep these automated checks and project rules in mind:

- **Existing installs and saved formats (`upgrade/Versioned.kt`, `backup/BackupContents.kt`):**
  Never delete an old reader. Extending `files/linux-app-display.json` (`linux/AppDisplay.kt`,
  currently `VERSION = 1`, backed up in `BackupPart.LinuxApps`) must keep reading v1 files with safe
  defaults (`optBoolean("game", false)`). Any new file under `files/` or preference key must be added
  to `BackupContents.kt` (either in a `BackupPart` or in `leftOutFiles` / `leftOut`), or
  `BackupContentsTest` will fail.
- **Two builds (`foss` vs `play`):**
  Every Android API used in this plan (`requestUnbufferedDispatch`, `requestPointerCapture`,
  `Process.setThreadPriority`, `Surface.setFrameRate`, `Window.setSustainedPerformanceMode`,
  `PerformanceHintManager`, `AHardwareBuffer`, `ASurfaceControl` / `ASurfaceTransaction`) requires
  **no Android manifest permission** and works identically in `foss` and `play`. If an optional
  background-process trim (`KILL_BACKGROUND_PROCESSES`) is ever added, check whether Google Play
  allows it in `app/play-permissions.txt` (`checkPlay*Permissions` task); if restricted, declare it
  only in `app/src/foss/AndroidManifest.xml` and gate callers with `context.declares(...)`.
- **Comment policy (`CommentPolicyTest.kt`):**
  `CommentPolicyTest` scans all tracked **and untracked** (`.kt`, `.kts`, `.c`, `.h`, `.sh`, `.py`)
  source files against `app/src/test/resources/comment-baseline.txt` (note: `.patch` files are not
  scanned, but new `.c`/`.h` files for native code or a Vulkan layer are). A comment is only exempt
  if it starts with one of the external nouns in `SourceComments.external` (`Android`, `AOSP`,
  `Compose`, `Kotlin`, `JVM`, `JNI`, `Wayland`, `Mesa`, `Vulkan`, `OpenGL`, `EGL`, `Linux`, `proot`,
  `glibc`, `bionic`, `Arch`, `pacman`, `Play`, `Samsung`, `Pixel`, `OEM`, …), contains an issue ref
  (`#123`) or `https://` URL, or is a license/tool directive (`SPDX-License-Identifier`,
  `shellcheck `, …). Express internal logic through clear names and types instead of comments. If you
  delete an old baseline comment (for example in `wlbridge.c`), lower the baseline afterwards with:
  `UPDATE_COMMENT_BASELINE=1 ./gradlew :app:testFossDebugUnitTest --tests '*CommentPolicyTest*' --rerun`.
- **UI text & OWL language level:**
  Any user-visible Android UI string must go into `res/values/strings_<area>.xml` and all 22
  `values-*` folders via `scripts/add-string.py` (`HardcodedTextTest` enforces this; German stays
  lowercase where English is and uses casual *du*). `Compiler.LEVEL` is currently `35` (unreleased on
  this branch); if new `appAction` words are exposed to widgets, record them at level `35` in
  `owl/.../Schema.kt` and update `app/src/main/assets/widgets/docs/` plus stock `.owl` string tables.
  Never write `inline` functions in `owl` that `app` calls (JVM 17 vs JVM 11).
- **UI package boundary (`UiImportTest`):**
  Only `ui/`, `widgets/render/` and the root package may import `dev.omalauncher.ui.*`. Shared types
  belong in `wayland/`, `linux/`, `system/`, `graphics/` or `theme/`.
- **PRoot rebuild hash (`app/build.gradle.kts`):**
  Any edit to `patches/proot/**` or `scripts/fetch-proot.sh` changes the SHA-256 checked against
  `app/src/main/jniLibs/arm64-v8a/.source` during `pre*Build`. Re-run `./scripts/fetch-proot.sh`
  after changing any file in `patches/proot/`.
- **Verification suite & device safety:**
  Run `./gradlew :owl:test :app:testFossDebugUnitTest :owl:owlJar`,
  `./gradlew :app:assembleFossDebug :app:lintFossDebug :app:lintPlayDebug`, and
  `./scripts/sanitize-c.sh` before calling a milestone done. On a phone, test exclusively against
  `OMALAUNCHER_PKG=dev.omalauncher.dev` (`-Pomalauncher.devSuffix=.dev`) via `scripts/dev.sh`
  (always pass single-line commands to `scripts/dev.sh exec '...'` — multi-line strings report
  `"it didn't start"` even when they run); never touch or uninstall `dev.omalauncher`.

---

## Why the current pipeline leaves FPS and input latency on the table

At `2712×1220` (3.31 MP, **13.23 MB** per 32-bit frame; **794 MB/s** per stream at 60 FPS):

1. **Four-copy frame path & CPU–GPU serialization (`MESA_VK_WSI_DEBUG=sw`):**
   - **Client side (Mesa `wsi_common_wayland.c` software path):** `vkQueuePresentKHR` cannot pass a
     sync fence over `wl_shm`. It submits a GPU detile/copy if needed, **blocks the client CPU thread
     on `vkWaitForFences` until the GPU finishes rendering the whole frame**, and CPU-`memcpy`s
     13.23 MB into the `wl_shm` pool. Instead of FEX + DXVK recording frame $N+1$ on the CPU in
     parallel with the GPU rendering frame $N$ ($\text{frame} = \max(T_{\text{GPU}}, T_{\text{CPU}})$),
     CPU and GPU serialize, losing 20–35% throughput and adding 15–25 ms latency even when the GPU
     appears to be the limit. It also forces decompression out of **AFBC** (Mali) / **UBWC** (Adreno)
     and flushes the SoC's shared System Level Cache (SLC).
   - **Compositor side (`Compositor.kt` + `wlbridge.c`):** `storeCopy` reads 13.23 MB from `wl_shm`,
     byte-swizzles BGRA $\to$ RGBA per pixel into a `calloc`'d `PixelStore` (+26.5 MB DRAM traffic),
     and `windowBlit` copies `PixelStore` into `ANativeWindow_Buffer` (+26.5 MB DRAM traffic). When
     the game uses a lower resolution (e.g. `1356×610` via `wp_viewporter`), `windowBlit` drops off
     `memcpy` onto a scalar C loop across all 3.31 million screen pixels on the CPU instead of
     letting Android's Display Hardware Composer (DPU) scale the `1356×610` buffer in hardware.
2. **Compounding input-to-photon delays:**
   - Android batches `MotionEvent`s (sticks, triggers, mouse, touch) to Choreographer vsync (+4–16 ms)
     unless `requestUnbufferedDispatch` is requested.
   - Touch taps on `pixelUnits` clients (Wine, Xwayland) wait for finger lift, then wait
     `CLICK_SETTLE_MS = 40` + `CLICK_HOLD_MS = 90` (**+130 ms** hardcoded delay).
   - Input & render threads (`wl-input`, `wl-writer`, `wl-client`, `wl-render`) run at default nice
     `0` instead of `THREAD_PRIORITY_URGENT_DISPLAY` (`-8`), and `wl-input` contends on
     `synchronized(server)` against 13.23 MB `calloc` calls in `Surface.upload()`.
   - `WindowRenderer` caps all windows at 60 Hz via `FramePacer(60)` (adding up to 15.6 ms of vsync
     hold jitter on 120 Hz screens even for 35 FPS games), waits for Choreographer even after an idle
     vsync interval, and sends `wl_surface.frame` callbacks *after* `ANativeWindow` lock/blit/post.
   - DXVK queues 1–2 frames ahead by default when GPU-bound at 30–35 FPS (+30–60 ms render-queue lag).

---

## Phase 1: Quick, high-impact fixes (Compositor bugs, latency, `wl_shm` & mouse grab)

### M1: Multi-surface deferred uploads, atomic subsurface updates, and full `wp_viewporter` cropping

Fixes WebKitGTK / Epic Games Launcher UI elements appearing and disappearing, memory/fd leaks,
inter-subsurface tearing, and wrong viewport crops.

> **Device context for Epic's WebKitGTK (`GAMES-FEX-XWAYLAND.md`):** Epic's UI runs a native aarch64
> `WebKitWebProcess` with `WEBKIT_DMABUF_RENDERER_FORCE_SHM=1` on `llvmpipe` (`EPIC_UI=llvmpipe`),
> passing composited frames through `wl_shm` and Wayland subsurfaces. Do **not** switch WebKitGTK to
> `EPIC_UI=gpu` (Zink on PanVK) while testing M1: PanVK hits a GPU page/CSF fault on Epic's shaders
> (`CSF group 0 fatal error`, exception `0xc1`,
> https://github.com/zenithblue-oss/panvk-kbase-android/issues/73). Also note FEX's own EGL thunk is
> an incomplete stub, so x86 GL processes cannot thunk EGL directly.

#### 1. Root cause in `Client.defer` + `Surface.apply`

- In `app/src/main/kotlin/dev/omalauncher/wayland/Client.kt` (`lines 90–95`), `Client` holds a single
  `private var deferred: Deferred? = null` and throws `IllegalStateException("one deferred job per
  request")` if `defer()` is called twice during one Wayland request.
- In `app/src/main/kotlin/dev/omalauncher/wayland/Compositor.kt` (`lines 287–316`), a single
  `wl_surface.commit` (opcode 6) on a parent surface runs `apply(latched)`:
  1. If the parent attached a buffer, `upload()` calls `client.defer { ... }`.
  2. Lines 306–309 then iterate over synchronized child subsurfaces:
     `children.forEach { it.applyPending(); it.surface.applyCached() }`.
  3. The first synced child with a cached buffer attach calls `upload()`:
     - If `fresh`, it allocates `PixelStore(w, h, opaque)` (`Native.storeAlloc` $\to$ `calloc`).
     - It calls `buffer.pool.ref()`.
     - It calls `client.defer { ... }` $\to$ **throws `IllegalStateException`** (also triggered when
       a parent attaches no buffer itself, but $\ge 2$ synced subsurfaces have cached buffer commits,
       or when `wl_subsurface.set_desync` calls `flushIfDesync()` across nested subsurfaces).
  4. `Client.dispatch` (`lines 271–275`) catches and logs `Exception`, aborting `Surface.apply()`
     midway:
     - The child's `PixelStore` native heap block is leaked (`target.free()` never runs).
     - `buffer.pool.ref()` is never decremented, leaking the `ShmPool` `mmap` and file descriptor.
     - `buffer.release()` is never sent, starving the client's swapchain/shm pool.
     - `frames += latched.frames` (line 305, *after* `upload()`) never executes on the failing child,
       permanently dropping its `wl_surface.frame` callback and stalling WebKitGTK's compositor.
     - All remaining sibling subsurfaces, `role?.onCommit()`, and `surfaceCommitted(this)` are skipped.

#### 2. Required code changes

- **`wayland/Client.kt`:**
  - Replace `private var deferred: Deferred? = null` with `private val deferred = ArrayList<Deferred>(4)`.
  - `fun defer(work: Deferred) { deferred += work }`.
  - In `Client.run()` (`lines 214–234`): when `deferred.isNotEmpty()`, copy/drain `deferred` into a
    reusable local `jobs = ArrayList<Deferred>(4)` inside `synchronized(server)`, break out of the
    inner `synchronized(server)` loop to run every `job` in `try { job.run() } catch (e: Exception)`
    so one bad job cannot skip cleanup of subsequent jobs, clear `jobs`, and continue parsing `buf`.
- **`wayland/Compositor.kt`:**
  - **Move `Native.storeAlloc` outside `synchronized(server)`:** Do not call `Native.storeAlloc` in
    `PixelStore`'s constructor while holding `synchronized(server)` (zeroing 13.23 MB takes ~1–3 ms
    and blocks `wl-input` and `WindowRenderer.buildScene()`). Construct `PixelStore` lazily or call
    `target.ensureAllocated()` inside the `client.defer` block before `buffer.copyTo(...)`.
  - **Leak-proof `upload()`:** Wrap the body of `client.defer { ... }` in `try { ... } finally {
    buffer.pool.unref(); buffer.release() }` so `ShmPool` refs and `wl_buffer.release` are guaranteed
    even on `OutOfMemoryError` or disconnection.
  - **Coalesced commit notification for subsurface trees:** When a parent `commit()` flushes $K$
    surfaces (`parent` + synced `children`), run all $K$ `storeCopy` uploads and `replaceStore`
    swaps before firing a single `client.server.contentChanged(parent)` at the end of the deferred
    batch, rather than waking `WindowRenderer` after the parent upload while children are not yet
    copied (which caused half-painted WebKitGTK subsurfaces).
- **Full `wp_viewporter` source rectangle (`wayland/Viewporter.kt`, `Compositor.kt`, `WindowRenderer.kt`, `Native.kt`, `cpp/wlbridge.c`):**
  - Define `data class SourceRect(val x: Float, val y: Float, val width: Float, val height: Float)`.
  - In `ViewportResource.request` opcode `1` (`set_source`, `Viewporter.kt` lines 44–48):
    - Read all four `wl_fixed_t` arguments: `x = rawX / 256f`, `y = rawY / 256f`,
      `w = rawW / 256f`, `h = rawH / 256f`.
    - Per `wp_viewporter` spec: if all four raw ints are `-256` (`-1.0` in `wl_fixed_t`), unset
      `pendingSource = null`; if `x < 0f || y < 0f || w <= 0f || h <= 0f`, post protocol error
      `BAD_VALUE = 0` on the `wp_viewport` object. (Also if `destination == null` at commit time and
      `w` or `h` is not an integer, post `BAD_VALUE`; if `src.x + src.w > bufferWidth / bufferScale`
      or `src.y + src.h > bufferHeight / bufferScale`, post `OUT_OF_BUFFER = 2`).
  - Fix `Surface.damageRects(buffer, latched)` (`Compositor.kt` lines 348–364):
    - `latched.bufferDamage` (`wl_surface.damage_buffer`, opcode 9) is already in buffer pixels.
    - `latched.damage` (`wl_surface.damage`, opcode 2) is in **surface-local** coordinates:
      - When `destination != null` or `source != null`, map surface rect `(dx, dy, dw, dh)` to buffer
        pixels using `src = source ?: SourceRect(0f, 0f, buffer.width.toFloat() / s, buffer.height.toFloat() / s)`
        and `dst = destination ?: (src.width.toInt() to src.height.toInt())`:
        - `bx0 = floor((src.x + dx * src.width / dst.first) * s).toLong()`
        - `by0 = floor((src.y + dy * src.height / dst.second) * s).toLong()`
        - `bx1 = ceil((src.x + (dx + dw) * src.width / dst.first) * s).toLong()`
        - `by1 = ceil((src.y + (dy + dh) * src.height / dst.second) * s).toLong()`
  - Update `Native.windowBlit` (`Native.kt` + `wlbridge.c` lines 322–371):
    - Accept source rectangle in buffer pixels (16.16 fixed-point `srcX16, srcY16, srcW16, srcH16`,
      defaulting to `0, 0, st->width << 16, st->height << 16` when no viewport source is set).
    - Compute `scaled = (dw << 16) != srcW16 || (dh << 16) != srcH16`.
    - When `!scaled`, offset `src` by `(srcY16 >> 16) * st->width + (srcX16 >> 16)` and keep the fast
      `memcpy` row path! When `scaled`, step `sx = srcW16 / dw` and `sy = srcH16 / dh` starting from
      `srcX16` and `srcY16`, clamping indices to `[0, st->width - 1]` and `[0, st->height - 1]`.
  - Update `WindowRenderer.collectDirty` (`lines 224–229`) so buffer damage `d` is mapped from the
    cropped `src` region to `(layer.x, layer.y, layer.width, layer.height)`.

#### 3. Unit tests

- `app/src/test/kotlin/dev/omalauncher/wayland/`:
  - `SubsurfaceCommitTest`: parent + 3 synced subsurfaces each attaching buffers in one parent commit
    succeeds without throwing, releases all 4 `wl_buffer`s, and preserves all 4 `wl_surface.frame`
    callbacks; `set_desync` on a parent with 2 cached children flushes both cleanly.
  - `ViewportDamageTest`: `wl_surface.damage` with `wp_viewport` destination downscaling (`800×600`
    buffer, `400×300` destination) damages the full `800×600` buffer instead of only `(0, 0, 400, 300)`,
    and cropped `set_source` maps damage to the right buffer sub-rect.

---

### M2: Low-latency input dispatch, thread priorities, frame callback ordering, high-refresh-rate unlocking, and gamepad/tap refinements

Cuts general input-to-photon latency by **15–40 ms** (and Wine/Xwayland touch click delay by **~100 ms**).

#### 1. Unbuffered Android `MotionEvent` dispatch

- By default, Android holds touch, mouse and joystick `MotionEvent`s until Choreographer's
  `CALLBACK_INPUT` vsync phase (+4–16 ms).
- In `LinuxWindowActivity.kt` (`WindowSurfaceView.onAttachedToWindow` and on the input receiver View):
  ```kotlin
  requestUnbufferedDispatch(
      InputDevice.SOURCE_MOUSE or
          InputDevice.SOURCE_GAMEPAD or
          InputDevice.SOURCE_JOYSTICK or
          InputDevice.SOURCE_TOUCHSCREEN or
          InputDevice.SOURCE_MOUSE_RELATIVE,
  )
  ```
- Also request unbuffered dispatch on `window.decorView` in `LinuxWindowActivity.create()` when
  opening an app window (not needed for terminal windows) so `dispatchGenericMotionEvent` receives
  DualShock/DualSense/Xbox stick and trigger `MotionEvent`s immediately at 125–500 Hz Bluetooth/USB
  report rate.
- **Gotcha with unbuffered dispatch + Compose:** Compose's `Modifier.pointerInput` may still schedule
  coroutine continuations on its dispatcher. For mouse (`SOURCE_MOUSE`, `SOURCE_MOUSE_RELATIVE`) and
  direct touch in `LinuxWindowActivity`, handling `View.onGenericMotionEvent` and `View.onTouchEvent`
  on a lightweight transparent Android `View` (or directly on `WindowSurfaceView` when nothing sits
  above it) avoids Compose pointer coroutine overhead and allocation per sample.

#### 2. Display & input thread priorities

- All Wayland server and render threads currently run at nice `0` (`THREAD_PRIORITY_DEFAULT`), where
  6–8 FEX/DXVK threads easily preempt them for 5–15 ms.
- Set Android display priorities (requires **no** permission; allowed for any app on its own threads):
  - `wayland/WindowRenderer.kt` (`line 120`):
    `HandlerThread("wl-render", Process.THREAD_PRIORITY_URGENT_DISPLAY)` (`-8`).
  - `wayland/WaylandServer.kt` (`line 71`): inside `wl-input`'s thread factory runnable wrapper, call
    `Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)` before running tasks.
  - `wayland/Client.kt` (`line 183`): at the start of `writeLoop()` (`wl-writer-$fd`), set
    `Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)`.
  - `wayland/WaylandServer.kt` (`line 103`): at the start of `wl-client-$fd`, set
    `Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)` (`-4`).

#### 3. `wl_surface.frame` callback timing, immediate first-in-vsync draw, and 90/120+ Hz support

- **Send `flushFrames` before `draw()` (`wayland/WindowRenderer.kt` lines 203–214):**
  - Currently `flushFrames` runs *after* `ANativeWindow_lock` + `windowClear` + `windowBlit` +
    `windowCanary` + `ANativeWindow_unlockAndPost`, delaying `VK_PRESENT_MODE_FIFO_KHR` clients by
    2–4 ms into their next frame.
  - Snapshot the surfaces needing frame callbacks during `synchronized(server) { buildScene() }`, and
    call `flushFrames(timeMs)` **immediately before** `draw(layers)` (or right after `buildScene()`).
  - **Timestamp monotonicity rule:** `Choreographer.FrameCallback` passes `frameTimeNanos` in the
    `System.nanoTime()` (`CLOCK_MONOTONIC`) timebase, so `(nanos / 1_000_000).toInt()` is monotonic
    milliseconds. When drawing immediately outside Choreographer, use
    `(System.nanoTime() / 1_000_000).toInt()` (never `SystemClock.uptimeMillis()`, which differs by
    deep-sleep duration and would jump backwards!).
- **Immediate draw after an idle interval (`wayland/WindowRenderer.kt`):**
  - Track `@Volatile private var lastDrawNanos = Long.MIN_VALUE / 2`.
  - In `requestFrame()`: if `System.nanoTime() - lastDrawNanos >= minFrameIntervalNanos` and
    `frameRequested.compareAndSet(false, true)`, post directly to `handler` (`handler.post(::drawNow)`)
    instead of waiting for `Choreographer.postFrameCallback`!
  - Only schedule `choreographer.postFrameCallback(callback)` when a commit arrives *within*
    `minFrameIntervalNanos` of `lastDrawNanos` (coalescing rapid 2D widget commits into one post per
    vsync while letting GPU-bound 30–55 FPS games present to `BLASTBufferQueue` with **0 ms**
    compositor wait!).
- **Unlock `FramePacer(60)` for GPU / game windows (`WindowRenderer.kt`, `Seat.kt`, `Runtime.kt`):**
  - Add `var uncappedRefresh: Boolean` on `WindowRenderer` (true when `runtime.gpu.active` and the
    window is an `LinuxWindowActivity` SurfaceView — keep embedded `TextureView` tiles on home at
    60 Hz!).
  - When `uncappedRefresh` is true, `minFrameIntervalNanos = vsyncPeriod * 7 / 8` (follows native
    90/120/144 Hz display without `FramePacer(60)` skipping odd vsyncs).
  - On `Build.VERSION.SDK_INT >= Build.VERSION_CODES.R` (API 30+), call
    `surface.setFrameRate(if (uncappedRefresh) displayRefreshRate else 60f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)`
    (on API 31+, pass `Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS` unless `display.game` is true) so
    LTPO screens stay at 120 Hz during Bluetooth controller gameplay when touchscreen input is idle.
  - Add `refreshMHz: Int = 60_000` to `OutputInfo` (`WaylandServer.kt`, populated from
    `Display.getRefreshRate()` in `Runtime.updateOutput()`) and send it in `OutputResource.sendState()`
    (`Seat.kt` lines 30–31) when `gpu.active` is true.

#### 4. Frame-paced synthetic click for Wine / Xwayland touch taps (`ui/WindowManager.kt`)

- In `WindowManager.click()` (`lines 153–168`, `219–220`), `pixelUnits` clients currently wait
  `CLICK_SETTLE_MS = 40L` after `pointerMotion` before pressing `button`, and `CLICK_HOLD_MS = 90L`
  before releasing.
- Replace fixed 40/90 ms delays with commit-driven progression:
  - Attach a lightweight one-shot listener on `hit.surface` (or `toplevel`): advance
    `motion` $\to$ `button(true)` as soon as the client commits its next frame (with a `25 ms`
    fallback timeout if the client does not redraw on hover), and advance `button(true)` $\to$
    `button(false)` on the following commit (with a `35 ms` fallback timeout). At 60 FPS this cuts
    synthetic tap lag from **130 ms to ~33 ms** while guaranteeing the game's frame loop saw both
    the hover position and the down state across distinct frames.

#### 5. Gamepad D-pad / digital-trigger fallbacks & zero-allocation encoding (`linux/GamepadBridge.kt`, `linux/PadEncoder.kt`)

- **`GamepadBridge.kt` (`lines 12–19`):**
  - Some Bluetooth/USB controllers emit D-pad *only* as `KEYCODE_DPAD_UP/DOWN/LEFT/RIGHT` `KeyEvent`s
    without `AXIS_HAT_X`/`AXIS_HAT_Y`, and digital triggers *only* as `KEYCODE_BUTTON_L2`/`R2` without
    `AXIS_LTRIGGER`/`AXIS_RTRIGGER`. Currently lines 14–15 swallow those keys without emitting
    `EV_ABS` records.
  - Track `private var sawAnalogHat = false` and `private var sawAnalogTriggers = false` (set when
    `abs(hatX) > 0f || abs(hatY) > 0f` or `leftTrigger > 0f || rightTrigger > 0f` in `motion()`).
    Until analog hat/trigger motion is seen from that deviceId, translate `KEYCODE_DPAD_*` into
    `ABS_HAT0X`/`ABS_HAT0Y` (`-1, 0, +1`) and `KEYCODE_BUTTON_L2`/`R2` into `ABS_Z`/`ABS_RZ`
    (`255` on down, `0` on up); reset flags on `release()` or device change.
- **`PadEncoder.kt` (`lines 68–109`):**
  - Replace per-call `intArrayOf(...)`, `Records(...)`, `ByteBuffer.allocate(...)` and `.copyOf(...)`
    with a single reusable `IntArray(8)` and preallocated `ByteBuffer.allocate(MAX_RECORDS * RECORD_SIZE)`
    inside `PadEncoder` (guarded by `@Synchronized` or main-thread confinement), passing `(array, len)`
    directly to `PadStreams.send(bytes, len)` (`Os.write(stream.fd, bytes, 0, len)`). Eliminates all
    heap allocations during 500 Hz unbuffered stick movement.

---

### M3: `wl_shm` native RGBA formats, NEON fast paths, single-copy `ShmBuffer` blit, DPU hardware scaling, and fullscreen overlay cleanup

Cuts `wl_shm` CPU pixel work by **2× to 8×** and enables zero-cost hardware bilinear scaling when
running games below native panel resolution (e.g. `1356×610` on a `2712×1220` phone).

#### 1. Advertise `WL_SHM_FORMAT_ABGR8888` & `WL_SHM_FORMAT_XBGR8888` (`Compositor.kt`, `wlbridge.c`)

- Android's `ANativeWindow` uses `WINDOW_FORMAT_RGBA_8888` and `WINDOW_FORMAT_RGBX_8888` (bytes
  `R, G, B, A` in little-endian memory). Currently `ShmResource` (`Compositor.kt` lines 405–408)
  only advertises `0` (`ARGB8888`, bytes `B, G, R, A`) and `1` (`XRGB8888`, bytes `B, G, R, X`),
  forcing Mesa Vulkan WSI & Zink into `VK_FORMAT_B8G8R8A8_*` and forcing `wlbridge.c` to byte-swap
  every pixel on the CPU.
- Wayland `wl_shm` format constants for little-endian `R, G, B, A` / `R, G, B, X` (DRM fourcc values):
  - `WL_SHM_FORMAT_ABGR8888 = 0x34324241` (`'A' | ('B' << 8) | ('2' << 16) | ('4' << 24)`)
  - `WL_SHM_FORMAT_XBGR8888 = 0x34324258` (`'X' | ('B' << 8) | ('2' << 16) | ('4' << 24)`)
- **FEX thunk safety:** `wl_shm::format` has event signature `"u"`, already supported by FEX's
  `libwayland-client` thunk. Mesa's `wsi_common_wayland.c` maps `ABGR8888`/`XBGR8888` directly to
  `VK_FORMAT_R8G8B8A8_SRGB` / `VK_FORMAT_R8G8B8A8_UNORM`.
- In `ShmResource.init`: emit `0`, `1`, `0x34324241`, `0x34324258`; accept all four in
  `ShmPool.request` opcode `0`, marking `opaque = (format == 1 || format == 0x34324258)`.
- **Critical `Store` alpha invariant in `wlbridge.c`:**
  - Look at `wlbridge.c` line 266 (`windowCanary` assumes opaque pixels have alpha `255` vs zeroed
    new buffers) and line 346 (`while (end < x1 && src[end - dx] >= 0xff000000u) end++;` when
    blitting onto a window).
  - For `XBGR8888` (`0x34324258`), the client's `X` byte in memory may be `0x00`. Therefore, in
    `storeCopy`:
    - For `XBGR8888`: copy with `d[x] = s[x] | 0xff000000u` (compiles to vectorized NEON `vld1q_u32` +
      `vorrq_u32` + `vst1q_u32` at full memory-copy bandwidth, with **no** `all &= p` reduction!) and
      set `st->translucent = 0` when full-surface.
    - For `ABGR8888`: copy `uint32_t p = s[x]; all &= p; d[x] = p;` (no shift/mask swizzle).
    - For `XRGB8888` (`1`): specialize out the `all &= p` reduction so clang vectorizes BGRA $\to$
      RGBX swizzling with NEON `vld4_u8`/`vst4_u8` without a loop-carried dependency.
    - For `ARGB8888` (`0`): keep `swizzle_row` with alpha tracking.

#### 2. DPU hardware scaling via dynamic `ANativeWindow_setBuffersGeometry` (`WindowRenderer.kt`, `wlbridge.c`)

- Today `WindowSurfaceView` passes physical view dimensions `(viewW, viewH)` (e.g. `2712×1220`) to
  `Native.windowCreate`, locking `ANativeWindow` buffer geometry to `2712×1220`. When a game selects
  `1356×610` from `sameAspectModes` (`Seat.kt` line 126), `windowBlit` runs a scalar nearest-neighbor
  C loop over 3.31M pixels instead of letting Android's hardware DPU scaler stretch `1356×610`.
- **How to enable DPU hardware scaling safely:**
  - Keep `viewWidth` and `viewHeight` in `WindowRenderer` for **input `hitTest(x, y)`** and scene
    layout calculations, while tracking `bufWidth` and `bufHeight` separately for the `ANativeWindow`
    buffer geometry!
  - Add `Native.windowResize(ptr, bufW, bufH, translucent)` in `wlbridge.c` calling
    `ANativeWindow_setBuffersGeometry(win->window, bufW, bufH, format)`.
  - In `WindowRenderer`: when `!translucent` and `layers.size == 1` (single toplevel surface, no
    popups or subsurfaces) and the single layer covers the full visible window (`layer.x == 0`,
    `layer.y == 0`, `layer.width == viewWidth`, `layer.height == visibleBottom()`, which holds for
    native size AND for every `sameAspectModes` mode within `ASPECT_TOLERANCE = 0.02f`!) and uses no
    partial `SourceRect` crop:
    - Target `bufWidth = store.width`, `bufHeight = store.height` (e.g. `1356×610`).
    - When `(bufWidth, bufHeight)` changes, call `Native.windowResize`, reset `buffers = BufferDamage()`,
      and set `redrawAll = true`.
    - Draw the single layer into `(0, 0, bufWidth, bufHeight)` at **1:1 scale** (`!scaled && opaque`
      $\to$ pure `memcpy` over 0.83M pixels instead of scalar loop over 3.31M pixels!).
    - Android's `SurfaceView` / HWC DPU automatically scales `(bufWidth, bufHeight)` to the
      `SurfaceView`'s `(viewWidth, viewHeight)` screen rect with hardware bilinear filtering at zero
      CPU and zero GPU cost.
  - Even better for non-matching aspect ratios (e.g. `1280×720` 16:9 on a 20:9 `2712×1220` screen):
    if `LinuxWindowActivity` sizes `WindowSurfaceView` inside the black background `Box` to the
    fitted aspect rectangle when `layers.size == 1` (or leaves `ANativeWindow` at `(viewWidth, viewHeight)`
    when letterboxed), 16:9 games can also get hardware DPU scaling without letterbox distortion.
  - Whenever a popup or subsurface appears (`layers.size > 1`), seamlessly switch `(bufWidth, bufHeight)`
    back to `(viewWidth, viewHeight)` so popups render at crisp native resolution.

#### 3. Single-copy fast path (skip `PixelStore` on full-surface single-layer commits)

- When a surface has no subsurfaces, its toplevel has no popups, and a commit attaches a `ShmBuffer`
  whose damage covers `(0, 0, buffer.width, buffer.height)`:
  1. Instead of copying `wl_shm` $\to$ `PixelStore` on `wl-client` and then `PixelStore` $\to$
     `ANativeWindow` on `wl-render`, hold `buffer.pool.ref()` on `surface.pendingDirect: ShmBuffer?`.
  2. If an older `pendingDirect` was not yet drawn by `WindowRenderer` (`MAILBOX` / uncapped client),
     immediately `unref()` and `release()` the superseded buffer — **zero bytes copied for dropped
     frames**.
  3. On `wl-render`, `Native.windowBlitShm(...)` locks `ANativeWindow` and copies (+ swizzles if
     `XRGB8888`/`ARGB8888`, or `vorrq_u32`/copy if `XBGR8888`/`ABGR8888`) directly from the `wl_shm`
     mapping into `ANativeWindow_Buffer` under `wlbridge.c`'s `SIGBUS` `sigsetjmp` guard, then
     unrefs the pool and sends `wl_buffer.release()`.
  4. **Safety with `BufferDamage` & idle transition:** If a popup later opens over that idle surface,
     or a subsequent commit carries *partial* damage while `PixelStore` is stale/absent, populate
     `PixelStore` from the retained last `ShmBuffer` before releasing it (by holding the last drawn
     `ShmBuffer` until the *next* `ShmBuffer` arrives, which is standard Wayland double/triple-buffer
     semantics — Mesa Vulkan WSI always allocates $\ge 3$ shm buffers; if a 2D client re-attaches or
     only allocated 1 buffer and hasn't committed in 32 ms, copy into `PixelStore` and release so a
     single-buffered legacy client can never deadlock!).

#### 4. Auto-hide `KeyboardButton` in fullscreen (`LinuxWindowActivity.kt`)

- In `LinuxWindowActivity.kt` (`line 394`), `KeyboardButton` is drawn in the Activity's Compose window
  above `SurfaceView`, forcing HWC/SurfaceFlinger to blend two full-screen layers every vsync.
- When `window.fullscreen` is true (or pointer capture / Game Mode is active) and the soft keyboard
  is hidden (`keyboard == 0`), hide `KeyboardButton` (or fade/hide it 3 seconds after window open /
  system-bar reveal; reveal it again temporarily whenever transient system bars are swiped in via
  `OnApplyWindowInsetsListener` checking `WindowInsetsCompat.Type.systemBars()` visibility!). That
  gives users an obvious way to reach the soft keyboard in fullscreen (swipe edge to peek bars $\to$
  `⌨` button appears too) while leaving zero Compose UI drawn over `SurfaceView` during gameplay.

---

### M4: Mouse grab, pointer lock & relative motion (`zwp_relative_pointer_v1` + `zwp_pointer_constraints_v1` + FEX thunk + Android pointer capture)

Fixes Rocket League menu button hover (`TODO.md` line 14) and implements mouse grab / FPS camera
aiming (`TODO.md` line 13).

#### 1. Why Rocket League menu hover failed & how FEX's Wayland thunk works

- Wine's `winewayland.drv` and SDL2/SDL3 use `zwp_relative_pointer_manager_v1` for Windows `WM_INPUT`
  (RawInput) and DirectInput mouse deltas; Unreal Engine 3 (Rocket League) updates cursor/hover state
  from those deltas.
- FEX's `ThunkLibs/libwayland-client` dispatches Wayland events from host `libwayland-client.so` to
  x86_64 guest callbacks by matching the `wl_message` event signature string in
  `wl_proxy_add_listener`. Unstable `wayland-protocols` interfaces (`wp_viewporter`,
  `zxdg_decoration_manager_v1`, `zwp_relative_pointer_manager_v1`, `zwp_pointer_constraints_v1`) embed
  their `wl_interface` tables directly inside the guest binary (`winewayland.drv`), so they need **no**
  `fex_wl_exchange_interface_pointer` entry in `OnInit()` — they only need every event signature in
  their listener structs listed in `Guest.cpp` and `Host.cpp`!
- Signatures emitted by the two protocols:
  - `zwp_relative_pointer_v1::relative_motion`: **`"uuffff"`** (currently missing in FEX!).
  - `zwp_locked_pointer_v1::locked` / `unlocked`: **`""`** (empty signature — already handled!).
  - `zwp_confined_pointer_v1::confined` / `unconfined`: **`""`** (already handled!).

#### 2. FEX patch update (`app/src/main/assets/fex/0003-wayland-thunk-ff-and-list-helpers.patch` & `install.sh`)

- In `ThunkLibs/libwayland-client/Guest.cpp` (right next to `"ff"`):
  ```cpp
  } else if (signature == "uuffff") {
    host_callbacks[i] = WaylandAllocateHostTrampolineForGuestListener<'u', 'u', 'f', 'f', 'f', 'f'>(callback[i]);
  ```
- In `ThunkLibs/libwayland-client/Host.cpp` (right next to `"ff"`):
  ```cpp
  } else if (signature == "uuffff") {
    WaylandFinalizeHostTrampolineForGuestListener<'u', 'u', 'f', 'f', 'f', 'f'>(callback);
  ```
- **Backward-compatibility stamp for existing hand-built FEX installs:**
  - In `assets/fex/install.sh` (`build()`), after `ninja -C "$BUILD" install`, write a stamp file
    `/usr/local/share/omalauncher/fex-thunk-uuffff` (add to `BackupContents.leftOutFiles` only if in
    `files/`, `/usr/local` inside `arch/` is already covered by `"arch"`).
  - In `WaylandServer` / `Fex.kt`: advertise `zwp_relative_pointer_manager_v1` and
    `zwp_pointer_constraints_v1` whenever FEX is **not** installed (native arm64 apps get it
    unconditionally!) OR `/usr/local/share/omalauncher/fex-thunk-uuffff` exists. An older hand-made
    FEX build on a dev phone then won't stall Wine until its thunk is rebuilt.

#### 3. Wayland wire specification (`wayland/PointerProtocols.kt`, registered in `WaylandServer.globals`)

- **`zwp_relative_pointer_manager_v1` (version 1):**
  - Request `0` (`destroy`): `destroy()`.
  - Request `1` (`get_relative_pointer`): `newId = args.newId()`, `pointer = args.obj()` $\to$
    register `RelativePointerResource(client, newId, version)`.
- **`zwp_relative_pointer_v1` (version 1):**
  - Request `0` (`destroy`): `destroy()`.
  - Event `0` (`relative_motion`):
    ```kotlin
    val us = System.nanoTime() / 1_000L
    send(
        event(0)
            .uint((us ushr 32).toInt())
            .uint(us.toInt())
            .fixed(dx)
            .fixed(dy)
            .fixed(dxUnaccel)
            .fixed(dyUnaccel),
    )
    ```
     follow with `pointer.frame()` on all v5+ `PointerResource`s of that client.
  - **Crucial for menu hover:** Emit `relative_motion` not only while locked/captured, but **also on
    ordinary uncaptured pointer motion** (`dx = x - lastX`, `dy = y - lastY` in surface coordinates
    while `pointerFocus === surface`)! Wayland spec explicitly specifies that `zwp_relative_pointer_v1`
    delivers relative deltas whenever the pointer moves, constrained or not.
- **`zwp_pointer_constraints_v1` (version 1):**
  - Protocol error `ALREADY_CONSTRAINED = 1` (if the surface already has an active lock or confine for
    this seat).
  - Request `0` (`destroy`): `destroy()`.
  - Request `1` (`lock_pointer`): `newId = args.newId()`, `surface = client.get<Surface>(args.obj())`,
    `pointer = args.obj()`, `region = args.obj()` (optional `Region`), `lifetime = args.uint()`
    (`1 = ONESHOT`, `2 = PERSISTENT`).
  - Request `2` (`confine_pointer`): same arguments, creates `ConfinedPointerResource`.
- **`zwp_locked_pointer_v1` / `zwp_confined_pointer_v1` (version 1):**
  - Locked requests: `0 = destroy`, `1 = set_cursor_position_hint(x: fixed, y: fixed)` (save hint so
    unlocking warps logical pointer focus coordinates there), `2 = set_region(region: obj?)`.
    Events: `0 = locked()`, `1 = unlocked()`.
  - Confined requests: `0 = destroy`, `1 = set_region(region: obj?)`.
    Events: `0 = confined()`, `1 = unconfined()`.
  - Lifecycle: activate when `toplevelOf(surface) === wm.focused` and Android pointer capture succeeds;
    send `locked()` / `confined()`. When constraint is destroyed or window loses focus (`Super+Esc`,
    `onWindowFocusChanged(false)`, popup outside), send `unlocked()` / `unconfined()`; if `ONESHOT`,
    mark permanently inactive so it never re-activates; if `PERSISTENT`, re-activate on re-focus.

#### 4. Android pointer capture (`LinuxWindowActivity.kt`)

- Expose observable state `val pointerCaptured: Boolean` on `XdgToplevel` (or `WindowManager`) true
  when the window's focused surface wants an active `locked_pointer` or `confined_pointer`.
- In `LinuxWindowActivity` (`WindowSurfaceView`, which is `focusable = true`,
  `defaultFocusHighlightEnabled = false`):
  - When `pointerCaptured && hasWindowFocus()`: call `surfaceView.requestFocus()` and
    `surfaceView.requestPointerCapture()` (API 26+, `minSdk = 29` so always available).
  - Override `onCapturedPointerEvent(event: MotionEvent): Boolean` on `WindowSurfaceView`:
    - `ACTION_MOVE`: `dx = event.x / scale`, `dy = event.y / scale` $\to$ deliver directly to
      `server.postInput { relativePointerMotion(dx, dy) }` (and for `confined_pointer`, clamp virtual
      `(cursorX + dx, cursorY + dy)` to the surface/confine region and also send `pointerMotion`!).
    - `ACTION_BUTTON_PRESS` / `ACTION_BUTTON_RELEASE` (or check `event.buttonState` bitmask against
      `MotionEvent.BUTTON_PRIMARY`, `BUTTON_SECONDARY`, `BUTTON_TERTIARY`, `BUTTON_BACK`,
      `BUTTON_FORWARD` $\to$ `BTN_LEFT`, `BTN_RIGHT`, `BTN_MIDDLE`, `0x113`, `0x114`).
    - `ACTION_SCROLL`: `event.getAxisValue(MotionEvent.AXIS_HSCROLL)` / `AXIS_VSCROLL` $\to$ `wm.scroll`.
  - When `!pointerCaptured`: call `surfaceView.releasePointerCapture()`.
  - `Super+Esc` in `LinuxWindowActivity.dispatchKeyEvent`: if pointer capture is active, release
    capture (or leave window as today, which drops window focus and automatically releases Android
    pointer capture).

---

## Phase 2: System, PRoot, FEX, shader cache & Game Mode optimizations

### M5: PRoot CPU pinning topology fix (`home_cpu` off the sole Prime core) & host `libfastpath.so` for FEX

#### 1. Keep `home_cpu` off a single-core Prime cluster (`patches/proot/0002-pin-syscall-heavy-tracees.patch`)

- **Problem:** Modern Android arm64 SoCs use asymmetric 3-tier clusters with **a single Prime core**
  (e.g. 1× Cortex-X4 + 3× Cortex-A720 + 4× Cortex-A520, or 1+5+2). `affinity_init()` (`lines 260–273`)
  picks the CPU with the maximum `cpu_capacity`, which is always that sole Prime core (`cpu7`).
  - During gameplay under FEX (where `libfastpath.so` is currently stripped), any game/DXVK/Wine
    thread that makes two intercepted syscalls within 1 ms gets pinned onto `cpu7` alongside `proot`
    and `wineserver`, competing on one core for up to 20–40 ms.
  - Worse, when `set_pinned(tracee, false)` unpins the compute-heavy game thread (`lines 291–295`), it
    executes `CPU_CLR(home_cpu, &others); sched_setaffinity(tracee->pid, ..., &others)` — **forcibly
    migrating the game's main/render thread OFF the phone's fastest Cortex-X4 core**!
- **Change in `affinity_init()` (`0002-pin-syscall-heavy-tracees.patch`):**
  1. Read `capacities[cpu]` for all CPUs in `all_set`. Find `max_cap` and count how many CPUs have
     `capacities[cpu] == max_cap` (`top_count`).
  2. Also find `second_cap`, the highest capacity strictly less than `max_cap` (`> 0`).
  3. If `top_count == 1 && second_cap > 0 && cpus >= 4`, pick `home_cpu` as the last CPU with
     `capacities[cpu] == second_cap` (an A720 Big core — still fast ~35 µs ptrace round-trips, while
     leaving the sole Cortex-X4 Prime core completely uncontested and never excluded by `CPU_CLR`!).
     If `top_count >= 2` (homogeneous big cluster, e.g. 2× A78 + 6× A55 or 4+4), keep picking from
     `max_cap` as today.
  4. Re-run `./scripts/fetch-proot.sh` and `scripts/proot-bench` to verify ptrace round-trip latency
     and multi-thread throughput.

#### 2. Keep `libfastpath.so` active for host glibc calls inside `/usr/bin/FEX` (`patches/proot/fastpath/fastpath.c` & `foreign_runner.c`)

- **Problem:** `patches/proot/foreign/foreign_runner.c` (`lines 25–47, 74`) deletes `LD_PRELOAD` from
  `envp` whenever `PROOT_FOREIGN_RUNNER` expands an x86/x86_64 ELF to `/usr/bin/FEX <x86_binary>`,
  because if `LD_PRELOAD=/usr/local/lib/libfastpath.so` remains in `environ`, FEX passes it to the
  emulated x86_64 `ld-linux-x86-64.so.2`, which rejects the aarch64 `.so`.
  - Dropping `LD_PRELOAD` before `execve("/usr/bin/FEX")` means **host aarch64 `/usr/bin/FEX` itself
    and every host thunk library (`libvulkan_panfrost.so`, `libvulkan_freedreno.so`, `libEGL_mesa.so`)
    lose `libfastpath.so`** — every Mesa shader cache `openat`/`statx`/`fstat`/`close`, Vulkan ICD
    lookup, and host file read traps through `ptrace`/`seccomp` into `proot`!
- **Safe solution:**
  - In `foreign_runner.c`: instead of deleting `LD_PRELOAD`, set `PROOT_SCRUB_PRELOAD=1` (or keep
    `LD_PRELOAD` only when it equals `/usr/local/lib/libfastpath.so`).
  - In `patches/proot/fastpath/fastpath.c` (`find_libc_functions` `__attribute__((constructor))`):
    walk `extern char **environ` (via `dlsym(RTLD_DEFAULT, "environ")`); if `PROOT_SCRUB_PRELOAD=1` is
    present, remove `PROOT_SCRUB_PRELOAD=1` and strip `/usr/local/lib/libfastpath.so` from
    `LD_PRELOAD` (deleting `LD_PRELOAD` if nothing else was in it) **in-place in `environ` as soon as
    host `ld-linux-aarch64.so.1` loads `libfastpath.so` into `/usr/bin/FEX`, before `FEX`'s `main()`
    snapshots `environ` for the x86 guest!**
  - **Verification:** Confirm `FEX` runs x86_64 `/bin/true`, `wine --version`, and `glxinfo`/`vkcube`
    with zero `ld.so` warnings on stderr, while `FASTPATH_STATS` shows host Vulkan/Mesa `openat`/`stat`
    calls hitting `COUNT(0)` (untraced fastpath).

---

### M6: Single-file Mesa shader cache (`linux/GpuDrivers.kt`)

- Under proot, Mesa's default multi-file disk cache (`~/.cache/mesa_shader_cache/ab/cdef...`) creates
  and stats thousands of tiny files during DXVK/game startup and streaming shader compilation.
- In `app/src/main/kotlin/dev/omalauncher/linux/GpuDrivers.kt` (`GpuDriver.env`, `lines 51–56`), add:
  ```kotlin
  "MESA_DISK_CACHE_SINGLE_FILE=1",
  "MESA_SHADER_CACHE_MAX_SIZE=2G",
  ```
- Mesa's single-file Fossilize (`foz_cache` / `mesa_shader_cache_db`) stores all compiled PanVK,
  Turnip, and Zink pipelines in a small fixed set of indexed DB files (`foz_pipelines.foz` + index),
  cutting cold/warm game load syscalls dramatically (`TODO.md` line 17).
- Add a check to `GpuTest.kt` verifying `GpuDriver.env` includes the cache variables and still passes
  `probeScript` syntax checks.

---

### M7: FEX build flags, proactive `PROT_EXEC` masking & TSO / cache tuning (`assets/fex/`)

#### 1. Proactive `PROT_EXEC` masking (`app/src/main/assets/fex/0002-exec-fallback-on-eacces.patch`)

- Currently `0002-exec-fallback-on-eacces.patch` calls `::mmap(..., prot, ...)` and
  `::mprotect(addr, len, prot)` *with* `PROT_EXEC` first, and only retries with `prot & ~PROT_EXEC`
  after the kernel fails with `EACCES`.
- On Android, every `EACCES` from SELinux `execmod` enters the kernel's SELinux AVC denial / audit
  path (`auditd` / `logd`), and FEX's SMC tracking (`mtrack`) calls `GuestMprotect` repeatedly as
  Wine and WebKit's JavaScriptCore JIT load/modify pages.
- Because FEX translates all x86 code to its own host JIT buffers and **never** executes guest x86
  pages directly on the ARM64 CPU (while recording the guest's requested `prot` in its own
  `VMATracking` structures for `/proc/self/maps`), strip `PROT_EXEC` up front in `GuestMmap` and
  `GuestMprotect`:
  ```cpp
  const int host_prot = (prot & PROT_EXEC) ? ((prot & ~PROT_EXEC) | PROT_READ) : prot;
  ```
  (adding `PROT_READ` ensures an execute-only `PROT_EXEC` guest mapping stays readable by FEX's
  frontend decoder!).

#### 2. Host ARMv9 codegen flags (`app/src/main/assets/fex/install.sh`)

- In `install.sh` (`build()`, `lines 91–99`), add host-only compiler flags (do **not** add these to
  `toolchain_x86_64.cmake` / `toolchain_x86_32.cmake`):
  `-DCMAKE_C_FLAGS="-mcpu=native -O3" -DCMAKE_CXX_FLAGS="-mcpu=native -O3"`
  so `clang++` emits native LSE atomics, ARMv8.4+/ARMv9 `ldapr` load-acquire instructions (which FEX
  uses directly for faster TSO emulation when compiled for an RCPC-capable target!), and core-specific
  scheduling.
- Test `-DENABLE_LTO=THIN` with `lld` on device: if peak RSS during `libFEXCore` linking stays under
  2 GB with `-j4`, enable `THIN`; otherwise keep `ENABLE_LTO=OFF` so 8 GB phones don't OOM during build.

#### 3. FEX TSO & AppConfig presets (`install.sh` & `TODO.md` line 15)

- Full x86 TSO memory ordering barriers on ARM64 cost 30–50% CPU overhead in DXVK and Unreal/Unity
  games.
- In `install.sh` (`config()`), or via a launcher-managed `/root/.fex-emu/AppConfig/` template / Game
  Mode `FEX_*` environment variables (FEX accepts `FEX_TSOENABLED=0`, `FEX_VECTORTSOENABLED=0`,
  `FEX_MEMCPYSETTSOENABLED=0`, `FEX_HALFBARRIERTSOENABLED=1` per process via environment variables,
  which means **no global `Config.json` edit is needed** and Game Mode in M8 can apply it cleanly per
  app!):
  - Default safe Game Mode FEX env:
    - `FEX_VECTORTSOENABLED=0` (SSE/AVX vector loads/stores never rely on x86 store-load TSO in games)
    - `FEX_MEMCPYSETTSOENABLED=0` (`REP MOVS`/`STOS` strings)
    - `FEX_HALFBARRIERTSOENABLED=1`
  - Benchmark `FEX_TSOENABLED=0` A/B on `RocketLeague.exe` + Wine (`wineserver`/`wine64-preloader`),
    and check whether `FEX` commit `9e48af430ede0a47ed31fad0d76e1aebe8e1549e` writes/reads a code
    cache before keeping `DiskCache` options.

---

### M8: Per-window Game Mode (`X-Omalauncher-Game`), Android ADPF, audio latency, in-window quick menu & RAM relief

Addresses `TODO.md` lines 6, 11, 16 and 20.

#### 1. Why `android:appCategory="game"` cannot go on `dev.omalauncher`

- Android's `GameManagerService` and OEM Game Boosters (Xiaomi/HyperOS Game Turbo, Samsung GOS, Pixel
  Game Dashboard) inspect `ApplicationInfo.category == CATEGORY_GAME` **per package**, never per
  `<activity>` or `<activity-alias>`. Setting `appCategory="game"` on `dev.omalauncher` causes OEM game
  floating toolbars and high-power governors to trigger on the user's **Home Screen**.
- Instead, Omalauncher applies Android's window-, surface-, audio- and kernel-scheduler-level game
  APIs **only while a `LinuxWindowActivity` for an app marked `game = true` is resumed**.
  *(Note: if OEM Game Turbo's kernel LMK purge is ever strictly required later, the only clean way on
  Android is an optional tiny ~50 KB companion APK `dev.omalauncher.game` carrying
  `android:appCategory="game"` and a single `SurfaceView` activity connected over a local binder/socket).*

#### 2. Per-app `game` setting (`LinuxApps.kt`, `AppDisplay.kt`, `DisplayCommands.kt`, `omalauncher.sh`)

- **`linux/LinuxApps.kt`:** Parse `X-Omalauncher-Game=true` in `parseDesktopEntry()` into
  `LinuxApp.game: Boolean = false`.
- **`linux/AppDisplay.kt`:**
  - Add `val game: Boolean = false` to `AppDisplay` (`LinuxAppCatalog.displayOf(app)` seeds `game`
    from `app.game` when no user override is stored, matching `orientation` and `fullscreen`).
  - Support `"game"` (`copy(game = true)`) and `"normal"` (`copy(game = false)`) in `AppDisplay.with()`,
    `SETTINGS`, and `AppDisplayStore` (backward-compatible v1 JSON read via `o.optBoolean("game", false)`,
    write `.put("game", d.game)`).
- **`linux/DisplayCommands.kt` & `assets/omalauncher.sh`:**
  - Include `"game" to bool(now.game)` in the JSON output of `omalauncher display <app>` and accept
    `game` / `normal` as `<setting>`. Update `assets/omalauncher.sh` usage text if it lists the
    `display` words (`OmalauncherScriptTest` checks agreement).
- **In-window quick overlay menu (`LinuxWindowActivity.kt`, `TODO.md` line 20):**
  - Only in `LinuxWindowActivity` (for Linux GUI windows, never on home or terminals): add an
    unobtrusive edge handle or small translucent pill (revealed when transient system bars appear or
    from a tiny edge swipe/button) opening a compact sheet to toggle:
    - Orientation (`landscape` / `portrait` / `auto`)
    - `fullscreen` / `windowed`
    - `game mode` (performance / low-latency profile)
    - `release mouse` / `show keyboard`
  - Add all labels via `scripts/add-string.py` across every `res/values*/strings_linux.xml`.

#### 3. What Game Mode does while the window is in front

1. **Android Dynamic Performance Framework (`PerformanceHintManager`, API 31+):**
   - Guard with `if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)`.
   - Obtain `context.getSystemService(PerformanceHintManager::class.java)`.
   - Collect TIDs: `WindowRenderer`'s `wl-render` thread TID (`HandlerThread.threadId`) plus active
     CPU-heavy guest TIDs (proot tracees run under Omalauncher's **own Android UID**, so reading
     `/proc/<pid>/task/*/stat` for the top 2–4 active game/DXVK threads is permitted without root;
     validate via `createHintSession(tids, targetDurationNanos)` and fall back to `[renderTid]` alone
     if Android rejects external child-process TIDs on a given kernel).
   - Call `hintSession.reportActualWorkDuration(frameWorkNanos)` on each rendered frame in
     `WindowRenderer`, and `hintSession.close()` in `LinuxWindowActivity.onPause()`.
2. **Sustained performance & wake lock (`LinuxWindowActivity.kt`):**
   - Keep `FLAG_KEEP_SCREEN_ON` enabled whenever `display.game` is true (many X11 / Wine games do not
     bind Wayland `zwp_idle_inhibit_manager_v1`, causing the screen to dim during controller play).
   - Check `powerManager.isSustainedPerformanceModeSupported`: test on device before enabling by
     default (on some phones `setSustainedPerformanceMode(true)` caps peak clocks for thermal
     steadiness, while ADPF `PerformanceHintManager` boosts dynamically; prefer ADPF on API 31+ and
     use `setSustainedPerformanceMode` only as a fallback or toggle).
3. **Low-latency Vulkan, DXVK & FEX environment on launch (`Runtime.kt` / `Proot.kt`):**
   - Add an `extraEnv: List<String> = emptyList()` parameter to `Proot.process(...)`.
   - When launching a `LinuxApp` whose `displayOf(app).game` is true, prepend defaults (placed
     *before* `/bin/sh -c script` so user wrapper scripts can still override any variable!):
     - `DXVK_CONFIG=dxvk.maxFrameLatency = 1; dxvk.maxDeviceMemory = 1536; dxvk.maxSharedMemory = 512; dxvk.numCompilerThreads = 2`
       - `maxFrameLatency = 1` cuts **25–35 ms** of GPU render-queue input lag at 30–35 FPS.
       - `maxDeviceMemory = 1536` + `maxSharedMemory = 512` prevents DXVK from pinning 3–4 GB of
         **unswappable** `kbase`/`kgsl` physical DMA RAM, which was forcing Android's `kswapd` into
         5–10 GB of zram swap thrashing!
     - `FEX_VECTORTSOENABLED=0`, `FEX_MEMCPYSETTSOENABLED=0`, `FEX_HALFBARRIERTSOENABLED=1`
     - `PULSE_LATENCY_MSEC=60`
4. **Low-latency game audio (`linux/AudioBridge.kt`):**
   - Add `setGameMode(active: Boolean)` on `AudioBridge`: when a game window is focused, switch to
     (or build) an `AudioTrack` with `AudioAttributes.USAGE_GAME`,
     `AudioTrack.PERFORMANCE_MODE_LOW_LATENCY`, and a ~60 ms buffer (`RATE * FRAME_BYTES * 6 / 100`)
     instead of the 200 ms `USAGE_MEDIA` buffer, returning to the power-saving 200 ms track when no
     game window is active.
5. **Memory reclamation when a game window maps (`TODO.md` lines 6 & 16):**
   - ** Compositor background stores:** When a `LinuxWindowActivity` is in `onStop()` (backgrounded,
     e.g. Epic Games Launcher sitting behind Rocket League) while a `game = true` window is focused,
     free or shrink `PixelStore`s of unmapped surfaces, and offer an optional `.desktop` key or helper
     hook (`X-Omalauncher-Suspend-Background=epic-games-launcher` or suspending `WebKitWebProcess` via
     `SIGSTOP` while the game window lives, `SIGCONT` when the game window closes — `SIGSTOP` pushes
     Epic/WebKit's 400+ MB working set cleanly to zram once with zero page-fault thrashing and zero
     risk of breaking EOS session child checks!).
   - **Launcher caches:** Release non-visible icon/wallpaper decode scratch caches while in Game Mode.

---

## Phase 3: Zero-copy Vulkan presentation (`VK_LAYER_OMALAUNCHER_wsi`)

Addresses `TODO.md` line 21 and removes the `MESA_VK_WSI_DEBUG=sw` ceiling (eliminating all 4 copies,
restoring async CPU–GPU pipelining via hardware sync fences, and keeping AFBC/UBWC hardware
compression where supported).

### Why a host Vulkan Implicit Layer instead of patching Mesa WSI

1. Look at `linux/GpuDrivers.kt` (`lines 143–174`) and `scripts/mesa/build-aarch64.sh` (`line 114`,
   `-Dvulkan-drivers=[]`): PanVK-kbase (`libvulkan_panfrost.so`) and Turnip-KGSL
   (`libvulkan_freedreno.so`) are **downloaded prebuilt `.so` binaries** with Mesa's Vulkan WSI
   statically compiled inside each driver. Patching Mesa's WSI would require maintaining custom forks
   and CI builds of *both* kernel-specific Vulkan drivers.
2. In FEX (`assets/fex/install.sh` lines 117–120), `"Vulkan": 1` thunks all guest Vulkan calls to the
   host aarch64 `libvulkan.so.1` loader. Therefore, **`vkCreateWaylandSurfaceKHR`,
   `vkCreateXcbSurfaceKHR`, `vkCreateXlibSurfaceKHR`, `vkCreateSwapchainKHR`, `vkAcquireNextImageKHR`,
   and `vkQueuePresentKHR` ALL execute in native aarch64 host space** for:
   - x86_64 Windows games (Wine / Proton / DXVK / VKD3D-Proton via FEX Vulkan thunk),
   - x86_64 Linux Vulkan apps (via FEX Vulkan thunk),
   - native arm64 Vulkan apps, and
   - OpenGL apps (via Zink Kopper $\to$ Vulkan WSI)!
3. A single ~600-line standalone aarch64 Vulkan implicit layer (`libVkLayer_omalauncher_wsi.so`) sits
   above both PanVK-kbase and Turnip-KGSL, requires **zero driver forks** and **zero FEX Wayland thunk
   changes**, and falls back transparently to Mesa's built-in `wl_shm` WSI if an extension is absent
   (e.g. Lavapipe software mode).

---

### M9: `AHardwareBuffer` allocator, `ASurfaceControl` child planes & WSI socket in `wlbridge.c`

#### 1. Matching a `VkSurfaceKHR` to an Omalauncher window without touching FEX's Wayland thunk

- Add a tiny **request-only** Wayland global `omalauncher_wsi_v1` (version 1) in `WaylandServer.globals`:
  - Request `0` (`destroy`): `destroy()`.
  - Request `1` (`associate`): `(surface: obj, token_hi: uint, token_lo: uint)` — records a 64-bit
    random token on `Surface.wsiToken` and notifies its `WindowRenderer`.
  - **Zero events** exist on `omalauncher_wsi_v1`. Even if an x86 guest ever inspected globals, a
    request-only protocol has no event signatures and can never trip FEX's Wayland thunk; moreover,
    only the host aarch64 Vulkan layer binds it (using the `wl_display*` and `wl_surface*` pointers
    passed to `vkCreateWaylandSurfaceKHR` on a private `wl_event_queue` via `wl_display_create_queue`
    + `wl_display_flush`, so the client's main queue is untouched!).
  - For X11/Xwayland Vulkan clients (`vkCreateXcbSurfaceKHR` / `vkCreateXlibSurfaceKHR`): add request
    `2` or match the X11 `Window` XID directly through `Xwm`'s `windows[xid]` table over the WSI
    socket (`HELLO_X11(xid)`), giving **zero-copy Vulkan on Xwayland too** without needing DRI3!

#### 2. Dedicated out-of-band WSI Unix socket (`$XDG_RUNTIME_DIR/omalauncher-wsi`)

Keep swapchain fd passing and per-frame fence traffic completely off the Wayland socket and outside
`synchronized(server)`:

- `wlbridge.c` listens on `$XDG_RUNTIME_DIR/omalauncher-wsi` (`SOCK_SEQPACKET | SOCK_CLOEXEC`, so
  message framing and `SCM_RIGHTS` fd attachment are atomic 1-syscall packet operations!).
- **Wire packets (little-endian fixed C structs):**
  1. `REQ_CREATE_SWAPCHAIN { u32 magic, op=1; u64 token; u32 width, height, format, image_count, opaque; u64 modifier; }`
     - Launcher allocates `image_count` (3 or 4) `AHardwareBuffer`s via `AHardwareBuffer_allocate`:
       - `format`: `AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM` (`1`), `R8G8B8X8_UNORM` (`2`), or
         `B8G8R8A8_UNORM` (`5`, only if `AHardwareBuffer_isSupported(&desc)` returns `1` on that phone!).
       - **DRM format modifier negotiation (crucial for Mali & Adreno):**
         - Phase 3a (guaranteed portable zero-copy linear): allocate with
           `usage = AHARDWAREBUFFER_USAGE_GPU_FRAMEBUFFER | AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE | AHARDWAREBUFFER_USAGE_COMPOSER_OVERLAY | AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN`
           (forces gralloc to pick linear layout `DRM_FORMAT_MOD_LINEAR = 0` while remaining zero-copy
           DMA-coherent / GPU-renderable and HWC-overlay-capable!). Extract `dma_buf` fd from
           `AHardwareBuffer_getNativeHandle(ahb)` (finding the fd in `handle->data[0..numFds-1]`
           whose `fstat` / `lseek(..., SEEK_END)` size $\ge \text{stride} \times \text{height} \times 4$,
           dup'd for `SCM_RIGHTS`), with `offset = 0`, `row_pitch = desc.stride * 4`,
           `modifier = DRM_FORMAT_MOD_LINEAR (0)`.
         - Phase 3b (optional compressed AFBC / UBWC upgrade): query the launcher's own Android Vulkan
           instance (`VK_ANDROID_external_memory_android_hardware_buffer` +
           `VK_EXT_image_drm_format_modifier`) on a test `AHardwareBuffer` allocated *without*
           `CPU_READ_OFTEN`; if Android's host Vulkan driver reports the exact `drmFormatModifier` and
           plane layout (`vkGetImageSubresourceLayout`) and the guest PanVK/Turnip driver lists that
           modifier in `VkDrmFormatModifierPropertiesListEXT`, pass that compressed modifier for full
           AFBC/UBWC bandwidth savings, automatically falling back to Phase 3a linear if unsupported!
     - Replies `RESP_SWAPCHAIN { u32 status, count, stride_bytes, offset; u64 modifier; }` with the
       `count` `dma_buf` fds attached in `SCM_RIGHTS`.
  2. `REQ_PRESENT { u32 op=2, image_index; }` + optional `acquire_sync_fd` in `SCM_RIGHTS`.
  3. `EVT_RELEASE { u32 op=3, image_index, window_width, window_height, suboptimal; }` + optional
     `release_sync_fd` in `SCM_RIGHTS` (carries current window dimensions so resizes/rotations set
     `suboptimal = 1` immediately without an extra round trip!).

#### 3. `ASurfaceControl` & `ASurfaceTransaction` presentation + popup Z-ordering (`wlbridge.c`)

- All required NDK symbols (`ASurfaceControl_createFromWindow`, `ASurfaceControl_release`,
  `ASurfaceTransaction_create`, `ASurfaceTransaction_setBuffer`, `ASurfaceTransaction_setGeometry`,
  `ASurfaceTransaction_setZOrder`, `ASurfaceTransaction_setVisibility`,
  `ASurfaceTransaction_setBufferTransparency`, `ASurfaceTransaction_setOnComplete`,
  `ASurfaceTransactionStats_getPreviousReleaseFenceFd`, `ASurfaceTransaction_apply`) are public in
  `<android/surface_control.h>` since **API 29 (`minSdk = 29`)** in `libandroid.so`.
- **Popup & subsurface Z-order rule (critical!):**
  - `WindowRenderer` draws `wl_shm` popups and subsurfaces into `SurfaceView`'s base `ANativeWindow`
    (Z = `0`).
  - If the Vulkan child `ASurfaceControl` (`"vk-wsi"`) sits at `Z = +1`, it will cover any `wl_shm`
    popup drawn into `SurfaceView`'s `ANativeWindow`!
  - **Clean solution:** Create a second child `ASurfaceControl` `"wl-overlay"` at `Z = +2` (allocated
    and shown **only** while `hasPopups` or `wl_shm` overlay subsurfaces exist over a WSI window, and
    hidden/released when closed), OR place `"vk-wsi"` at `Z = +1` when `layers.size == 1` and draw
    overlay popups into an `AHardwareBuffer`-backed `"wl-overlay"` at `Z = +2`. That keeps `"vk-wsi"`
    100% opaque during normal gameplay (zero full-screen alpha blending in HWC) while X11/Wayland
    menus and tooltips still appear cleanly on top!
- **Hardware fence handoff:**
  - On `REQ_PRESENT(idx, acquire_fd)`: pass `acquire_fd` directly to
    `ASurfaceTransaction_setBuffer(tx, vkSc, ahb[idx], acquire_fd)` (ownership transfers to
    `ASurfaceTransaction`), apply destination crop/aspect via `ASurfaceTransaction_setGeometry`
    (free hardware DPU scaling & centering!), and register `ASurfaceTransaction_setOnComplete`.
  - In `onTransactionComplete(ctx, stats)`: extract
    `int release_fd = ASurfaceTransactionStats_getPreviousReleaseFenceFd(stats, vkSc);` for the
    *previously* latched buffer index, and send `EVT_RELEASE(prev_idx, release_fd)` over the WSI
    socket (closing `release_fd` locally after `sendmsg`).
  - Also fire `wl_surface.frame` callbacks if the client attached any outside WSI.

---

### M10: Host Vulkan Implicit Layer (`libVkLayer_omalauncher_wsi.so`)

#### 1. Build & packaging

- Source: `scripts/mesa/wsi-layer/omalauncher_wsi.c` (note: `.c` files in `scripts/` are scanned by
  `CommentPolicyTest` — follow the external-subject comment rule or `SPDX-License-Identifier: MIT`).
- Build inside `scripts/mesa/build-aarch64.sh` (so it compiles against standard glibc + Vulkan headers
  + `wayland-client` headers and ships right inside `assets/mesa-zink/mesa-zink.tar.xz` under
  `/usr/local/omalauncher-mesa/lib/libVkLayer_omalauncher_wsi.so`, covered by `MESA_ZINK_TAR_SHA256`!).
- Layer JSON manifest written by `GpuDrivers.mesaZinkScript()` to
  `/usr/local/share/vulkan/implicit_layer.d/omalauncher_wsi.json`:
  ```json
  {
    "file_format_version": "1.0.0",
    "layer": {
      "name": "VK_LAYER_OMALAUNCHER_wsi",
      "type": "GLOBAL",
      "library_path": "/usr/local/omalauncher-mesa/lib/libVkLayer_omalauncher_wsi.so",
      "api_version": "1.3.0",
      "implementation_version": "1",
      "description": "Omalauncher zero-copy AHardwareBuffer WSI",
      "enable_environment": { "OMALAUNCHER_VK_WSI": "1" },
      "disable_environment": { "OMALAUNCHER_VK_WSI_DISABLE": "1" }
    }
  }
  ```

#### 2. Vulkan entrypoint interception & sync fallback matrix

- **`vkCreateInstance`:** Append `VK_KHR_get_physical_device_properties2`,
  `VK_KHR_external_memory_capabilities`, `VK_KHR_external_fence_capabilities`,
  `VK_KHR_external_semaphore_capabilities` if supported by the underlying ICD.
- **`vkCreateDevice`:** Query `vkEnumerateDeviceExtensionProperties` on the `VkPhysicalDevice`:
  - Require `VK_KHR_external_memory`, `VK_KHR_external_memory_fd`, `VK_EXT_external_memory_dma_buf`,
    `VK_EXT_image_drm_format_modifier`, and `deviceType != VK_PHYSICAL_DEVICE_TYPE_CPU`.
  - **Fallback rule:** If any required memory extension is missing (e.g. Lavapipe, or a process opting
    into software GL via `GALLIUM_DRIVER=llvmpipe` / `LIBGL_ALWAYS_SOFTWARE=1` such as Epic's
    `WebKitWebProcess`), mark the device `passthrough = true` and forward all `vk*Surface*` /
    `vk*Swapchain*` calls untouched to the next layer / driver (`MESA_VK_WSI_DEBUG=sw` remains the
    safety net!).
  - Also enable `VK_KHR_external_fence` + `VK_KHR_external_fence_fd` (and/or
    `VK_KHR_external_semaphore` + `VK_KHR_external_semaphore_fd`) when supported (`has_sync_fd = true`,
    checking `VkPhysicalDeviceExternalFenceInfo` for `VK_EXTERNAL_FENCE_HANDLE_TYPE_SYNC_FD_BIT`
    export/import).
- **`vkCreateSwapchainKHR`:**
  - Send `REQ_CREATE_SWAPCHAIN` (with `minImageCount.coerceIn(3, 4)`), receive `dma_buf` fds.
  - Create each `VkImage` with `VkExternalMemoryImageCreateInfo` (`DMA_BUF_BIT_EXT`) +
    `VkImageDrmFormatModifierExplicitCreateInfoEXT` (`modifier`, 1 plane, `offset`, `rowPitch`),
    query `vkGetImageMemoryRequirements`, find a compatible memory type, import each dup'd `fd` via
    `VkImportMemoryFdInfoKHR` (note: Vulkan takes ownership of the `fd` on successful
    `vkAllocateMemory`!), and bind with `vkBindImageMemory`.
  - If `oldSwapchain != VK_NULL_HANDLE`, mark old swapchain retired and close its WSI socket once
    in-flight presents complete.
- **`vkAcquireNextImageKHR` / `vkAcquireNextImage2KHR`:**
  - Initially images `0..count-1` are all free (`release_fd = -1`). Once all are in flight, read
    `EVT_RELEASE` from the non-blocking/pollable WSI socket (respecting `timeout`).
  - If `release_fd >= 0`:
    - When `has_sync_fd` import is supported and `semaphore`/`fence` was passed: import `release_fd`
      with `VK_SEMAPHORE_IMPORT_TEMPORARY_BIT` / `VK_FENCE_IMPORT_TEMPORARY_BIT`.
    - Otherwise: `poll({release_fd, POLLIN}, timeout_ms)`, `close(release_fd)`, and signal the caller's
      `semaphore`/`fence` via an empty `vkQueueSubmit` (or host-signaled fence).
  - Return `VK_SUBOPTIMAL_KHR` when `EVT_RELEASE.suboptimal != 0` so DXVK/Zink resizes cleanly on
    orientation or window size change.
- **`vkQueuePresentKHR`:**
  - **Path A (`has_sync_fd` export supported — Turnip-KGSL & sync_fd-capable PanVK):**
    Submit a `vkQueueSubmit` waiting on `pPresentInfo->pWaitSemaphores` and signaling an exportable
    `VkFence` (`VkExportFenceCreateInfo` with `SYNC_FD_BIT`), call `vkGetFenceFdKHR` to get
    `acquire_fd`, and immediately send `REQ_PRESENT(image_index, acquire_fd)` over the WSI socket!
    **Zero CPU stall — `vkQueuePresentKHR` returns in < 100 µs!**
  - **Path B (driver lacks `SYNC_FD` export on a given kbase build):**
    Submit `vkQueueSubmit` waiting on `pWaitSemaphores` and signaling a normal `VkFence`, then push
    `(fence, image_index)` onto a dedicated `THREAD_PRIORITY_DISPLAY` background worker thread inside
    the layer! That worker thread calls `vkWaitForFences` and sends `REQ_PRESENT(image_index, -1)`.
    **Even without `SYNC_FD`, the game's render/DXVK submit thread returns immediately from
    `vkQueuePresentKHR` without blocking, restoring full CPU–GPU overlap and still doing zero pixel
    copies!**

---

### M11: GPU probe verification & fallback toggles (`linux/GpuDrivers.kt`, `linux/Gpu.kt`)

- In `GpuDrivers.kt`:
  - Add `"OMALAUNCHER_VK_WSI=1"` alongside `"MESA_VK_WSI_DEBUG=sw"` in `GpuDriver.env` (keeping
    `MESA_VK_WSI_DEBUG=sw` in the env means any client or device that falls back through passthrough
    still lands safely on `wl_shm` instead of failing DRM init!).
  - Add `"OMALAUNCHER_VK_WSI_DISABLE=1"` to `SOFTWARE_ENV` (`lines 74–78`) so software mode never
    activates the layer.
  - Bump `MESA_ZINK_TAR_SHA256` after rebuilding `assets/mesa-zink/mesa-zink.tar.xz` with
    `scripts/mesa/build-aarch64.sh`; `Gpu.recheck()` will automatically unpack the updated bundle and
    re-probe on existing user installs (`Gpu.kt` lines 57–78)!
- In `GpuDrivers.probeScript()`:
  - Keep `vulkaninfo --summary` and `eglinfo -B -p surfaceless` checks, and verify `vulkaninfo` lists
    no loader errors with `OMALAUNCHER_VK_WSI=1` active.

---

### M12: Benchmarks & device validation matrix

Run and record before/after numbers on the dev package (`OMALAUNCHER_PKG=dev.omalauncher.dev`) for
each phase:

1. **WebKitGTK / Epic Games Launcher stability (after M1):**
   - `adb logcat -s wl.client wlbridge` while navigating Epic's library and store tabs for 2 minutes:
     zero `one deferred job per request` exceptions, zero missing/blinking subsurfaces, and stable
     `/proc/<launcher_pid>/maps` `wl_shm` count (no leaked `ShmPool` mappings).
2. **Frame pacing & input-to-photon latency (after M2–M4):**
   - Verify 120 Hz output in `wayland-info` and `adb shell dumpsys SurfaceFlinger --latency` on a
     120 Hz phone when `vkcube-wayland` runs (120 FPS instead of 60 FPS cap).
   - Verify Rocket League menu buttons highlight on mouse hover, `View.hasPointerCapture()` activates
     in 3D camera view, and `Super+Esc` cleanly releases pointer capture.
   - Verify controller stick/trigger latency with unbuffered dispatch and `dxvk.maxFrameLatency = 1`.
3. **Resolution scaling & CPU bandwidth (after M3):**
   - Run Rocket League (or `vkcube-wayland` / Weston simple-shm with `wp_viewporter`) at `1356×610` on
     a `2712×1220` phone: confirm `ANativeWindow` switches to `1356×610`, DPU scales with smooth
     bilinear filtering instead of pixelated nearest-neighbor, and launcher compositor CPU usage drops
     from ~50% of a core to < 10%.
4. **PRoot / FEX / Startup & Memory (after M5–M8):**
   - Measure cold & warm startup breakdown (Wine desktop, Epic, Rocket League title screen) with
     `MESA_DISK_CACHE_SINGLE_FILE=1` + host `libfastpath.so` retained in FEX + `home_cpu` off the
     Prime core.
   - Check `/proc/meminfo` (`SwapTotal - SwapFree`) during a 15-minute Rocket League session with
     `dxvk.maxDeviceMemory = 1536` and Epic/WebKit `SIGSTOP`ped: swap usage should drop from 5–10 GB
     to < 2 GB without stutters.
5. **Zero-copy Vulkan WSI (after M9–M11):**
   - Run `DXVK_HUD=fps,frametimes,gpuload,submissions` in Rocket League at `2712×1220` and `1356×610`
     with `OMALAUNCHER_VK_WSI=1` vs `OMALAUNCHER_VK_WSI_DISABLE=1`:
     - Compositor `storeCopy` / `windowBlit` CPU usage for the game window drops to **0%**.
     - Compare title-screen & in-arena FPS and 99th-percentile frame times.
   - Test edge cases on device:
     - Rotate phone 90° and 180° (`SENSOR_LANDSCAPE`) during active Vulkan rendering: `EVT_RELEASE`
       signals `VK_SUBOPTIMAL_KHR`, swapchain rebuilds without freezing.
     - Open an X11 or Wayland popup/dropdown over a Vulkan window: `"wl-overlay"` renders above
       `"vk-wsi"` and disappears cleanly when dismissed.
     - Switch to Home / Recents and return: `ASurfaceControl` detaches/reattaches without `SyncFence`
       leaks (`ls /proc/<pid>/fd | wc -l` stays flat across 20 focus switches).
     - Toggle GPU off in Settings › Linux: `SOFTWARE_ENV` disables the layer and Lavapipe continues
       rendering over `wl_shm`.

---

## Milestones checklist

- [x] **M1:** Multi-surface `Client.defer` list, `storeAlloc` outside `synchronized(server)`,
      coalesced subsurface commit notifications, and full `wp_viewporter` `set_source` cropping &
      damage mapping.
- [x] **M2:** `requestUnbufferedDispatch`, `THREAD_PRIORITY_URGENT_DISPLAY` on `wl-render` /
      `wl-input` / `wl-writer`, `flushFrames` before `draw()`, immediate post after idle interval,
      90/120+ Hz unlock + `Surface.setFrameRate`, commit-paced Wine touch clicks, and zero-alloc
      `PadEncoder` + digital D-pad/trigger fallback.
- [ ] **M3:** Advertise `XBGR8888`/`ABGR8888` in `wl_shm`, specialized NEON row copy/swizzle, DPU
      hardware scaling via dynamic `ANativeWindow_setBuffersGeometry`, single-copy `ShmBuffer` $\to$
      `ANativeWindow` fast path, and fullscreen `KeyboardButton` auto-hide.
- [x] **M4:** `'u','u','f','f','f','f'` in `0003-wayland-thunk-ff-and-list-helpers.patch` (with
      install stamp), `zwp_relative_pointer_manager_v1` + `zwp_pointer_constraints_v1`, uncaptured
      relative deltas for Wine hover, and Android `requestPointerCapture`.
- [x] **M5:** Move PRoot `home_cpu` off a single-core Prime cluster (`0002-pin-syscall-heavy-tracees.patch`)
      and retain host `libfastpath.so` inside `/usr/bin/FEX` while scrubbing `LD_PRELOAD` before
      guest x86 `ld.so`.
- [x] **M6:** `MESA_DISK_CACHE_SINGLE_FILE=1` and `MESA_SHADER_CACHE_MAX_SIZE=2G` in `GpuDrivers.kt`.
- [ ] **M7:** Proactive `PROT_EXEC` masking in `0002-exec-fallback-on-eacces.patch`, `-mcpu=native`
      host FEX build flags, and FEX TSO presets (`FEX_VECTORTSOENABLED=0`,
      `FEX_MEMCPYSETTSOENABLED=0`, `FEX_HALFBARRIERTSOENABLED=1`).
- [ ] **M8:** Per-app `X-Omalauncher-Game` (`AppDisplay`, `omalauncher display`, in-window quick
      menu), Android ADPF `PerformanceHintManager`, `FLAG_KEEP_SCREEN_ON`, low-latency `USAGE_GAME`
      audio track, `dxvk.maxFrameLatency = 1` + `maxDeviceMemory` cap, and background Epic/WebKit
      `SIGSTOP` + store trimming.
- [ ] **M9:** `omalauncher_wsi_v1` request-only token association, `$XDG_RUNTIME_DIR/omalauncher-wsi`
      `SOCK_SEQPACKET` server, `AHardwareBuffer` `dma_buf` exporter, and `ASurfaceControl` /
      `ASurfaceTransaction` presentation with `"wl-overlay"` popup Z-ordering in `wlbridge.c`.
- [ ] **M10:** `VK_LAYER_OMALAUNCHER_wsi` (`libVkLayer_omalauncher_wsi.so`) built in
      `scripts/mesa/build-aarch64.sh`, `VK_EXT_external_memory_dma_buf` swapchain import, hardware
      `SYNC_FD` fence handoff + async fence-worker fallback, and transparent Lavapipe passthrough.
- [x] **M11:** `OMALAUNCHER_VK_WSI` env wiring, `GpuDrivers.probeScript()` validation, and updated
      `MESA_ZINK_TAR_SHA256` bundle.
- [ ] **M12:** Device validation & before/after benchmark pass across WebKitGTK, `vkcube-wayland`,
      and Rocket League.

## Implementation status (2026-12-21)

Checked on a Mali-G720 phone in the dev copy unless noted.

| Milestone | State |
|-----------|-------|
| M1 | Done. An invalid source crop is clamped instead of raising a protocol error. |
| M2 | Done. The optional replacement of Compose pointer input was skipped. |
| M3 | Open: the single-copy `ShmBuffer` path. The rest is done; es2gears went from 74 to 117 FPS. |
| M4, M5, M6 | Done. `proot-bench` was not run for M5. |
| M7 | Open: LTO and the `FEX_TSOENABLED=0` comparison. |
| M8 | Open: the in-window quick menu, `SIGSTOP` and store trimming, sustained performance mode, guest threads in the hint session. DXVK is set through `dxgi.` and `d3d9.` keys. |
| M9 | Differs: no `omalauncher_wsi_v1` global, the launcher matches the client by peer pid and surface id. No `wl-overlay` plane: a window with layers above the Vulkan surface is copied instead. |
| M10 | Open: the fence worker for drivers without `SYNC_FD`, AFBC modifiers. X11 surfaces pass through. |
| M11 | Done. The Mesa bundle was rebuilt with the layer, and setting up GPU acceleration (or the next start of an existing install) installs it. |
| M12 | `vkcube` only. WebKitGTK and Rocket League are still to be checked. |

Layer compared with `OMALAUNCHER_VK_WSI_DISABLE=1`:

| Measure | With layer | Without |
|---------|------------|---------|
| Launcher CPU, `vkcube` FIFO, ticks per 10 s | 222 | 435 |
| `vkcube` CPU, FIFO, ticks per 10 s | 84 | 122 |
| Clear-only frames, mailbox, frames per second | 1872 | 394 |
| Click to client | 10 ms | 10 ms |
| Click to shown | 30-33 ms | 35-37 ms |
| Frames shown of 520 presented, FIFO, four runs | 520 | 519-520 |

Latency and frame counts come from `scripts/latency/measure.py`: injected mouse
clicks timed by `getevent`, and frame times from Perfetto's
`android.surfaceflinger.frametimeline` (`dumpsys SurfaceFlinger --latency`
reports a frozen present time on this phone). Touch sensor and panel response
are not included. FIFO swapchains need the plane's back pressure (Android 12+);
without it 10-13 of 520 frames were dropped. On Android 10 and 11 they still
can be.

Rocket League (Wayland, x86 under FEX) reaches its title screen with the layer at
36-41 FPS. It first froze on the splash screen: the layer swallowed DXVK's
swapchains without signaling their present fences. The layer now handles present
fences, image release and `present_wait2`.

