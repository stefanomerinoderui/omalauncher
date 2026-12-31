# Program Loading Acceleration (`fast-loading`)

This document explains the loading-acceleration changes implemented on the `fast-loading` branch (branched from `experimental-compositor-game-compatibility`), why each change was made, how to A/B-toggle them, and what was measured on a real phone and in the Android 36 `x86_64` emulator.

---

## Why Program Loading Was Slow

Static analysis of `proot`, `libfastpath.so`, FEX patches, `Proot.kt`, and the FEX wrapper scripts showed that slow startup across native Linux apps, x86/FEX apps (like Epic Games Launcher and Steam), and Proton/Wine games came from compounding syscall-interception, scheduling, and script overhead:

1. **Tracer preemption & single-core collapse under `proot`**:
   - `proot` runs a single event loop handling intercepted syscalls for every thread and child of a launched program, yet ran at default `nice 0`, letting guest JIT/shader/parser threads preempt the tracer and stall all syscall-waiting threads.
   - Patch `0002` pinned every thread with consecutive short runs (and its cloned children) onto `home_cpu`, collapsing multi-threaded startup onto one CPU core.
2. **Native fast-lane (`libfastpath.so`) gaps & loss after FEX**:
   - `fexwebkit.sh` and `PROOT_SCRUB_PRELOAD=1` stripped `LD_PRELOAD` for x86 processes, and native `aarch64` child processes (like `WebKitWebProcess`, `WebKitNetworkProcess`, and helper tools) did not have `libfastpath.so` restored.
   - `libfastpath.so` did not intercept `_FORTIFY_SOURCE` read opens (`__open_2`, `__open64_2`, `__openat_2`, `__openat64_2`), `fopen`/`fopen64`, `opendir`, or `syscall()` calls beyond `SYS_statx` (missing `SYS_openat`, `SYS_openat2`, `SYS_newfstatat`, `SYS_fstat`, `SYS_faccessat`, `SYS_faccessat2`, `SYS_readlinkat`, `SYS_close`)—causing glibc, FEX's `RootFSFD` `openat2(..., RESOLVE_IN_ROOT)` opens, and direct `syscall()` callers to fall back to slow `proot` ptrace traps.
3. **FEX `/proc/self/fd/<fd>` lookups**:
   - FEX's `ReplaceEmuFd()`, `TrackMmap()`, and `ReadELFHeaders()` repeatedly called `get_fdpath()` (`readlink("/proc/self/fd/<fd>")`) and parsed ELF relocations even for normal `RootFSFD` / non-`/proc` files or non-executable mappings, generating thousands of extra `proot`-trapped syscalls during library and asset loading.
4. **Per-launch `proot` overhead & sticky fastpath state**:
   - Every `libproot.so` launch forked a child to probe for the F2FS bug because `PROOT_F2FS_WORKAROUND` was not set by the launcher.
   - `files/arch.fastpath` persisted across launcher restarts; once any multi-threaded program set `shared->thread_cwds = 1`, relative path caching stayed degraded until manually removed.
5. **FEX wrapper script churn**:
   - `fexwebkit.sh` and `fexsteam.sh` rewrote helper hooks, shims, symlinks, and thunk configs on every launch, bumping `shared->paths` and invalidating `libfastpath.so`'s path cache across all guest processes.
   - `fexproton.sh` walked `/proc/[0-9]*` with per-PID `tr`/`awk`/`sed`/`grep` pipelines (hundreds of forks under `proot`) and ran a synchronous `find ... -delete` over `peshare` on every launch.

---

## Changes Made

### 1. `proot` Tracer Priority, Pinning Cap & Native Fast-Lane Restoration

- **`patches/proot/0014-prioritize-tracer-and-cap-pinning.patch`** *(new)*
  - Calls `setpriority(PRIO_PROCESS, 0, -10)` in `affinity_init()` (after the initial tracee forks, so `libproot.so` runs at `nice=-10` while guest tracees stay at `nice=0`). Configurable via `PROOT_NICE=<n>` or disabled via `PROOT_NICE=off`.
  - Caps simultaneously pinned tracees on `home_cpu` at `PROOT_MAX_PINNED` (default `2`; `0` disables the cap) and immediately unpins excess newly forked/cloned tracees that inherited `home_set` on their first stop.
- **`patches/proot/foreign/foreign_elf.h`**, **`foreign_elf.c`**, **`foreign_runner.c`**, **`foreign_check.c`** *(modified)*
  - Added `native_aarch64_elf()` (`EM_AARCH64`) and `in_rootfs()`.
  - When a process execs a native `aarch64` ELF inside the Arch rootfs, `foreign_runner_expand()` restores `LD_PRELOAD=/usr/local/lib/libfastpath.so` (without `PROOT_SCRUB_PRELOAD=1`, returning early if already present).
  - Extended `foreign_check.c` with unit tests for `native_aarch64_elf()`.

### 2. Expanded `libfastpath.so` (`arm64-v8a`)

- **`patches/proot/fastpath/fastpath_helpers.h`** *(new)*, **`fastpath_check.c`** *(new)*
  - Freestanding helper functions (`fp_is_read_open_flags()`, `fp_read_fopen_cloexec()`, `fp_openat2_kind()`) and a standalone host C unit test verified with ASan/UBSan.
- **`patches/proot/fastpath/fastpath.c`** *(modified)*
  - Exported `_FORTIFY_SOURCE` read-open symbols: `__open_2`, `__open64_2`, `__openat_2`, `__openat64_2` (non-read/create flags delegate to glibc's `__*_2` so `__chk_fail()` behavior stays intact).
  - Exported `fopen`, `fopen64` (plain read modes `"r"`, `"rb"`, `"re"`, `"rbe"`, `"reb"`) and `opendir` using `resolve()` + untraced `fast(SYS_openat)` + `libc_fdopen` / `libc_fdopendir` (returns `ENOENT` with zero `proot` traps). Both look up libc's functions on demand, because a library's constructor can call them before `libfastpath.so` has started.
  - Added `resolve_in_root()` and `openat2_at()` supporting `SYS_openat2` (`437`) with `resolve == 0` or `RESOLVE_IN_ROOT` (`0x10`) inside `dirfd` (used by FEX's `RootFSFD`).
  - Expanded the arm64 `syscall()` asm dispatcher beyond `SYS_statx` (`291`) to also handle `SYS_openat` (`56`), `SYS_close` (`57`), `SYS_newfstatat` (`79`), `SYS_fstat` (`80`), `SYS_faccessat` (`48`), `SYS_readlinkat` (`78`), `SYS_openat2` (`437`), and `SYS_faccessat2` (`439`).

### 3. FEX Patch `0014` — Avoid `/proc/self/fd/<fd>` Lookups Under `proot`

- **`app/src/main/assets/fex/0014-avoid-proot-proc-fd-lookups.patch`** *(new)*
  - Skips `ReplaceEmuFd()`'s `get_fdpath()` when opening from `RootFSFD` or for absolute paths outside `/proc/`, `/sys/`, and `/dev/fd/`.
  - Moves `FEX::get_fdpath(fd, Tmp)` in `TrackMmap()` inside the `S_ISREG && S_IXUSR` + `(prot & PROT_READ) && Inserted` branch (and lazily for the rare warning log).
  - Adds `NeedRelocations` and `Filename` parameters to `ReadELFHeaders()`: skips relocation parsing when only `DiskCache` needs `BuildID`, and opens `Filename` directly before falling back to `/proc/self/fd/<fd>`.
  - Verified clean apply against the pinned FEX commit `9e48af430ede0a47ed31fad0d76e1aebe8e1549e`.

### 4. FEX Patch `0015`: Forget Thunks of Unloaded Libraries

- **`app/src/main/assets/fex/0015-forget-thunks-of-unloaded-libraries.patch`** *(new)*
  - Fixes a crash of Steam at start (exit 139, last log line `ReexecSteamLinux: exiting`) that is older than this work. FEX's Vulkan thunk links host function addresses to guest code and never dropped the links. When the driver was unloaded and an x86 library was mapped at the same address, its code ran as a driver function.
  - FEX now drops the links, and the blocks compiled from them, when the guest maps something over the range.

### 5. Launcher Startup (`Proot.kt` & `BackupContents.kt`)

- **`app/src/main/kotlin/dev/omalauncher/linux/Proot.kt`** *(modified)*
  - Deletes `files/arch.fastpath` in `Proot.prepare()` so stale `shared->thread_cwds` state does not stick across launcher restarts.
  - Runs `Proot.probeF2fsBug(tmpDir)` once in `Proot.prepare()` and passes `PROOT_F2FS_WORKAROUND=0|1` in `process()`, eliminating `libproot.so`'s per-launch `fork()` probe.
- **`app/src/main/kotlin/dev/omalauncher/backup/BackupContents.kt`** *(modified)*
  - Added `"arch.fastpath"` to `leftOutFiles`.
- **`app/src/test/kotlin/dev/omalauncher/linux/ProotStartupTest.kt`** *(new)*
  - Unit test verifying `Proot.probeF2fsBug()` returns `false` on a normal directory and cleans up its probe directory.

### 6. FEX Wrapper Scripts & Tests

- **`app/src/main/assets/fex/fexwebkit.sh`** *(modified)*, **`app/src/test/kotlin/dev/omalauncher/linux/FexWebKitScriptTest.kt`** *(modified)*
  - Restores `LD_PRELOAD` (`/usr/local/lib/libfastpath.so`, overridable via `FEXWEBKIT_FASTPATH`) inside the native helper hook unless `PROOT_FASTPATH=off`.
  - Skips rewriting unchanged hook scripts and `webkit-thunks.json` to avoid invalidating `libfastpath.so`'s global path cache.
  - Exports `FEX_VECTORTSOENABLED=0`, `FEX_MEMCPYSETTSOENABLED=0` and `FEX_HALFBARRIERTSOENABLED=1` when unset. These are FEX's own defaults and `Runtime.kt` sets them already, so this changes nothing in speed.
- **`app/src/main/assets/fex/fexsteam.sh`** *(modified)*, **`app/src/test/kotlin/dev/omalauncher/linux/FexSteamScriptTest.kt`** *(modified)*
  - Added `write_if_changed` and guarded `ln -sfn` calls so unchanged container scripts, `id` shim, `/usr/lib/steam` link, and thunk configs are not rewritten on every launch.
  - Exports the same three TSO settings when unset, also without effect.
- **`app/src/main/assets/fex/fexproton.sh`** *(modified)*
  - Replaced per-PID `tr`/`awk`/`sed`/`grep` forks in `explorer_pid`, `prefix_has_game`, `list_epic_pids`, `stale_proton_pids`, `has_matching_process`, and `game_window_open` with a single-pass `proc_scan` helper using `python3 -I`. It gets its program lists through the environment: as arguments they end in `.exe`, and the scan took itself for a running game.
  - Moved `peshare` 30-day `find ... -delete` pruning to run at most once per day in the background using `$PESHARE_DIR_BASE/.pruned`.

---

## Verification Summary

### Host Tests, Builds, Lints & Sanitizers
- **C unit tests** (`gcc -O2 -Wall -Wextra -Werror -fsanitize=address,undefined`): `foreign_check.c`, `pinned_elsewhere_check.c`, and `fastpath_check.c` all passed.
- **`proot` + `libfastpath.so` builds**: Both `./scripts/fetch-proot.sh` (`arm64-v8a`) and `TARGET_ARCH=x86_64 ./scripts/fetch-proot.sh` succeeded with zero warnings/errors; `nm -D` verified all exported `libfastpath.so` symbols.
- **Gradle CI suite**: `:owl:test`, `:app:testFossDebugUnitTest` (including `CommentPolicyTest`, `BackupContentsTest`, `FexVersionTest`, `FexWebKitScriptTest`, `FexSteamScriptTest`, `FexProtonScriptTest`, `ProotStartupTest`), `:owl:owlJar`, `:app:assembleFossDebug`, `:app:lintFossDebug`, and `:app:lintPlayDebug` all passed.
- **C sanitizers**: `./scripts/sanitize-c.sh` passed.

### Android 36 `x86_64` Phone VM (`scripts/vm.sh`)
- **Tracer vs. guest scheduling priority**: Confirmed all `libproot.so` processes ran at `nice=-10` under the Android app sandbox (`Max nice priority = 40`), while guest processes stayed at `nice=0`.
- **Cached F2FS probe**: Confirmed `PROOT_F2FS_WORKAROUND=0` in `/proc/<proot_pid>/environ` on every launch.
- **`arch.fastpath` cleanup**: Verified `Proot.prepare()` removes stale `files/arch.fastpath` on app restart.
- **Pinning cap (`PROOT_MAX_PINNED=2`)**: With 6 syscall-heavy worker processes, uncapped (`PROOT_MAX_PINNED=0`) peaked at **4** simultaneously pinned tracees, while default (`PROOT_MAX_PINNED=2`) capped strictly at **2** (with `nproc` / `sched_getaffinity` still reporting all 6 CPUs).
- **6 workers mixing path calls and computing** (4 runs each): 1.19 s with `PROOT_NICE=off PROOT_MAX_PINNED=0`, 0.90 s with the defaults, 1.3 times as fast. Most of it comes from the pinning cap. A first run of 3 trials had shown 2.1 times; that didn't repeat.
- Only path calls, a single thread, and 6 threads beside 300 idle ones: no difference.
- **`fexproton.sh clean` under Android `proot`** (60 synthetic `/proc` entries): completed in **0.098s**.

---

### Phone (POCO X7 Pro, Android 17)

| | Before | After, old FEX | After, FEX with `0014` |
|---|---|---|---|
| `fopen` | 78 us | 5 to 8 us | |
| Opening a missing file | 59 us | 2 us | |
| `openat2` | 44 us | 4 to 6 us | |
| Steam's main window (median) | 55.6 s | 45.5 s | 45.9 s |
| Epic's pages | 9.6 to 10.1 s | 7.4 to 10.6 s | 7.2 to 7.4 s |
| Deep Rock Galactic's window | 45 to 54 s | 44 to 45 s | 35 to 41 s |

The first start after each change fills FEX's caches and isn't counted.

Steam crashed at start in 1 of 12 starts before this work and in 5 of 17 after it (2 of 13 with `0014`). With `0015`, 21 of 21 starts were good. A test that maps code over an unloaded driver died 4 of 4 times without the patch and passed 8 of 8 with it.

### Not Checked
- Whether the launcher itself stays smooth while `proot` runs at `nice=-10`.
- `fastpath_check.c` is run by hand; no script or CI job runs it.

---

## A/B Toggles

FEX has to be updated on the phone (settings › linux) for `0014` and `0015`; the launcher offers it by itself. The rest can be switched off at runtime:

- `PROOT_NICE=off`: no priority boost for the tracer (`-10`)
- `PROOT_MAX_PINNED=0`: no cap on pinned tracees (`2`)
- `PROOT_FASTPATH=off`: no `libfastpath.so`
