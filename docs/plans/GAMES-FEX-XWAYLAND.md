# Games, FEX and X11 on the phone: where things stand

Status: landed on branch `todo-features` (on top of `experimental-compositor-game-compatibility` /
`compositor-game-compatibility`, rebased onto upstream `main` at 2.1.0 `ea2a230b` with a backup of
the pre-rebase branch in `backup/compositor-game-compatibility-pre-rebase`).
Goal: make Windows games (Rocket League through Epic, GTA V through Rockstar, Steam, Proton/Wine,
FEX, DXVK and panvk on a Mali-G720) playable, and make the compositor, the guest and the launcher
good for that work.

This is the handoff for whoever continues. Where this file and the code disagree, the code is right.

## Working on a phone

- Test only in the dev copy `dev.omalauncher.dev`. Never uninstall, clear or touch the real
  `dev.omalauncher`: it is release-signed and holds the user's Linux install and widgets.
- `export OMALAUNCHER_PKG=dev.omalauncher.dev`, and `ANDROID_SERIAL` from `adb devices`. The user's phone
  connects over wireless adb and its port changes: read it each time. `dev.sh install|open|exec|shot`.
- The dev copy needs `-Pomalauncher.devSuffix=.dev` in `~/.gradle/gradle.properties` (already set on the
  user's machine); pass `-Pomalauncher.devSuffix=` for the release-like lint run.
- Build env: `JAVA_HOME=/usr/lib/jvm/java-17-openjdk ANDROID_HOME=$HOME/Android/Sdk ./gradlew
  -Porg.gradle.java.installations.paths=/usr/lib/jvm/java-17-openjdk ... < /dev/null`.
  `./scripts/fetch-proot.sh` has to be re-run after a change in `patches/proot`.
- A new APK install restarts Linux in the dev copy: it kills whatever runs there (Epic, a download, an
  install). Ask before installing while the user runs something.
- `dev.sh exec` brings home to the front, which hides a game window. The locked screen blocks `exec`.
  Avoid `pkill -f` patterns that match the command running them.
- Known failing tests, not ours: the 4 `MeshNativeTest` cases.

## What landed

- **Compositor**: wp_viewporter, display modes in the screen's shape for clients that bind it, centered
  windows, subsurfaces that wait for their parent, taps held across 2 frames (70-250 ms) for slow apps,
  mouse wheel scrolling, hardware pointer cursor / cursor hiding / pointer confinement, idle inhibit,
  fullscreen (including X11 fullscreen hiding system bars), floating freeform windows (`float`),
  landscape lock per app (`X-Omalauncher-Orientation`, edge slider panel, `omalauncher display`),
  hidden/suspended window state (`_NET_WM_STATE_HIDDEN` / `xdg_toplevel` suspended), Vulkan WSI layer
  ordering + `VK_KHR_present_wait` + diagnostics, MangoHud phone heat bridge (`PhoneHeat`, `stats`),
  an opening/running indicator (owl 35).
- **Input**: held keys stay down; a fake Xbox 360 pad through proot (`patches/proot/evdev`, `PadStreams`,
  `PadSysfs`) with force-feedback rumble (`GamepadRumble`), an on-screen controller overlay (`ScreenPad`,
  `pad`), and an x86 libudev stand-in (`assets/fex/udev-shim.c`) because Proton 11's winebus only finds
  pads through libudev.
- **Audio**: `AudioBridge` runs bundled PulseAudio 17 (`libpulseaudio.so`) outside proot with Linux's
  `pulseaudio` as fallback, pumping at audio priority with a 200 ms buffer.
- **X11**: `xwayland/` runs the guest's rootless Xwayland (needs `Xwayland` and `python3`, MIT-SHM off
  because proot uses memfd System V shm) with an in-app window manager (`Xwm`, a small X11 client in
  `X11.kt`). Each X window becomes an Android window; menus and tooltips become popups; fixed-size and
  minimum-size windows (Steam, Rockstar sign-in) keep their geometry and ICCCM configure replies. See
  `docs/ARCHITECTURE.md`.
- **Guest plumbing**: built-in XDG desktop portal (`linux/portal/`), DNS server ordering (`LinuxDns`),
  proot fast-core spreading, `/usr/local/bin/lsof` socket shim (`lsof-shim.c`), `omalauncher install`,
  native-vs-x86 switch in Packages, opening AppImages and Windows `.exe` files in Files, game-mode
  release of idle voice models and thumbnails (`Runtime.trimMemoryForGame`).
- **FEX**: Settings › Linux builds FEX on the phone or installs a cross-built arm64 prebuilt tarball
  (`scripts/fex/build-aarch64.sh`, `.sha256` checked, outdated-build warning), with patches 0001-0007
  (including x64 `robust_list`, `TracerPid: 0`, thunk relink, `/sys/devices/system/cpu/online` newline),
  the thunks, the udev shim, and 64/32-bit `libpeshare.so` (`assets/fex/peshare.c`), then adds
  `fexpacman`, `fexyay`, `fexwebkit`, `fexsteam` and `fexproton`. proot runs x86 and x86-64 ELFs through
  `PROOT_FOREIGN_RUNNER` (`patches/proot/foreign`), so they start by name. Per-app `fexcache` (with
  separate-folder presets including `steam` and `webkit`), `fastx87` and `fastmemory` switches live in
  the edge panel and `omalauncher display`.

## Facts that cost time to find

- **Never advertise a Wayland protocol that x86 (thunked) clients bind and that sends events whose
  signature FEX's guest thunk doesn't know.** `zwp_relative_pointer` sends `uuffff`: the thunk prints
  `Unknown wayland event signature descriptor` and Wine's desktop stalls. Request-only protocols
  (`xwayland_shell_v1`, idle inhibit) and native clients are safe. This is why mouse hover in Rocket League
  is still open.
- Wine (winewayland) ignores `wl_output.scale`. A client that creates a `wp_viewport` is treated as a
  "pixel units" client (`Client.pixelUnits`): scale 1, no division of configure sizes. Xwayland is marked the
  same way when it binds `xwayland_shell_v1`.
- Rootless Xwayland only handles a window once the window manager has redirected the root's subwindows with
  the Composite extension (manual). Without that it never sends `WL_SURFACE_SERIAL`.
- Override-redirect windows (Tk menus) become override-redirect only when mapped, so `Xwm` reads the flag
  from MapNotify, not from CreateNotify.
- `LD_PRELOAD=libfastpath.so` (aarch64) must not reach x86 processes: the foreign runner drops it.
- Rocket League sets fullscreen itself. Forcing `X-Omalauncher-Fullscreen=true` made Wine drop its window.
- Rocket League's game settings: `.../Sugar/pfx/drive_c/users/steamuser/Documents/My Games/Rocket League/TAGame/Config/TASystemSettings.ini`.
- The FEX build in this repo needs, besides the packages in `install.sh`, `-DCMAKE_CXX_SCAN_FOR_MODULES=OFF`
  (CMake 4.5 breaks fmt) and `python-packaging`. A scratch-prefix test build took about 15 minutes with 4
  jobs. `FEX_PREFIX=/some/dir sh install.sh build` builds without replacing `/usr/bin/FEX`.
- Android's SELinux denies `PROT_EXEC` on modified file mappings and proot has no `execveat`: those are the
  two local FEX patches. They must not go upstream (FEX rejects AI-written code).
- The performance limit measured on the Mali-G720 is the GPU at native 2712×1220 (30-35 FPS on the title
  screen), not the CPU. Rocket League's own dynamic resolution is on (`TASystemSettings.ini`).
- dmabuf: the guest has no `/dev/dri`, `/dev/dma_heap/*` is EACCES, and Mesa's Vulkan WSI never binds
  `zwp_linux_dmabuf_v1`. Zero-copy needs AHardwareBuffer in the launcher, a custom protocol and a Mesa patch.

- Epic's UI is fast with `fexwebkit` (`assets/fex/fexwebkit.sh`, see `docs/ARCHITECTURE.md`): 53-58 fps on an
  animated page against 4. `GDK_GL=disable`, `WEBKIT_DISABLE_DMABUF_RENDERER=1` or FEX's Wayland thunk in the UI
  process each turn compositing off without an error. `WEBKIT_EXEC_PATH` is ignored.
- `FEXWEBKIT_GL=gpu` (zink on panvk) ran the test page at 60 fps but faults on Epic's pages (`CSF group 0 fatal
  error`, exception 0xc1) and freezes the UI: https://github.com/zenithblue-oss/panvk-kbase-android/issues/73. `PANVK_DEBUG=force_simultaneous`
  avoids it (2026-12-23), and `fexwebkit` sets it and uses the GPU by default on PanVK. ANGLE instead of zink hits the same fault.
- FEX's EGL thunk is a stub (no `eglGetPlatformDisplay`, no `eglGetProcAddress`, no entry in `ThunksDB.json`).
- `dev.sh exec` with a multi-line command runs it but reports "it didn't start": pass one line. One of several KB never
  runs: `adb push` a script and copy it to `files/tmp` with `run-as`.

## Guest setup on the user's dev copy (not in the repo)

The user's FEX setup was hand-made and lives in the guest: `~/.fex-emu/` (`Config.json`,
`wine-env.sh` with the udev shim path and `PULSE_LATENCY_MSEC`, `start-xwayland`, the RootFS
`RootFS/CachyOS`, native WebKit helper shims under `native/webkit`), `~/.local/bin/{epic,
rocket-league-wayland}`, and a `.desktop` entry for Rocket League (landscape lock, `StartupWMClass=RocketLeague.exe`).
`rocket-league-wayland` defaults to no viewporter proxy (`WL_NO_PROXY=1`).

## Open work

See `TODO.md` in the checkout (untracked, the user's own list; add obvious optimizations there as
`- [ ]` lines, keep the trailing empty `- [ ]` last, never commit it). Still open for phone testing
or later decisions: phone verification of the `todo-features` items (marked `[~]` in `TODO.md`);
Discord presence (needs decision on closed-source SDK / Play vs FOSS / Discord app); FEX prebuilt
hosting URL; mouse hover (`uuffff` relative pointer thunk); GTA V story-load queue wedge and
Rockstar sign-in waits; startup time breakdown; compositor double-copy / zero-copy analysis;
Epic UI scroll glitches.
