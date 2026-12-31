#!/bin/bash
set -euo pipefail

# shellcheck source=scripts/proton-arm64/common.sh
. "$(dirname "$0")/common.sh"
PATCHES="$REPO/patches/proton-arm64/dxvk"
DXVK_COMMIT=104cf5c72298db77b12e86bb5159b1b6c077c1dc
DXVK_VERSION="v3.2.1-11-g104cf5c72298db7-GE-Proton(dirty)"
GE_COMMIT=328521370a8b98e5771add055d36ce598b2e3f41
GE_PATCHES=(
  layered-overlay-dxvk
  dxvk-preserve-swapchain-on-acquire-backpressure
  dxgi-defer-initial-fullscreen-for-probe-swapchains
  dxgi-follow-d3d12-fullscreen-client-resizes
  dxgi-keep-fullscreen-on-focus-loss
  black-desert-keep-fullscreen-on-focus-loss
  assassins-creed-keep-fullscreen-on-focus-loss
  dxgi-respect-output-hdr-state
  dxgi-auto-detect-hdr
  starcraft2-disable-constant-buffer-streaming-on-navi10
)
NATIVE_LIBRARIES=(
  c++ unwind mingw32 mingwex msvcrt moldname
  kernel32 advapi32 shell32 user32 gdi32 setupapi version dxgi d3d9 d3d11
)

usage() {
  cat >&2 <<EOF
scripts/proton-arm64/build-dxvk.sh: DXVK for the ARM64 build of GE-Proton11-20, built on a PC.

  patched   with patches/proton-arm64/dxvk
  plain     as GE-Proton builds it, to compare with

Writes aarch64-windows and i386-windows to $CACHE/out/dxvk-<patched|plain>.
Games keep the shader caches they already have: they carry the version of GE-Proton's own files.
Needs meson, ninja and glslang. JOBS picks how many jobs run at once ($JOBS).
EOF
  exit 2
}

fetch_ge_patches() {
  local ge="$CACHE/proton-ge-custom"
  [ -d "$ge/.git" ] ||
    git clone --filter=blob:none --no-checkout --depth 1 https://github.com/GloriousEggroll/proton-ge-custom.git "$ge"
  git -C "$ge" cat-file -e "$GE_COMMIT^{commit}" 2>/dev/null || git -C "$ge" fetch --depth 1 origin "$GE_COMMIT"
  git -C "$ge" checkout -q "$GE_COMMIT" -- patches/dxvk
  printf "$ge/patches/dxvk/%s.patch\n" "${GE_PATCHES[@]}"
}

apply_patches() {
  local src=$1 patch
  shift
  for patch in "$@"; do
    patch -d "$src" -Np1 --no-backup-if-mismatch <"$patch"
  done
  sed -i "s/@VCS_TAG@/$DXVK_VERSION/" "$src/version.h.in"
}

meson_list() {
  local item list=""
  for item in "$@"; do list+="'$item', "; done
  printf '[%s]' "$list"
}

native_link_args() {
  local lib="$CACHE/$LLVM_MINGW/aarch64-w64-mingw32/lib" entry_points="$CACHE/native-entry-points.a" name
  rm -f "$entry_points"
  llvm-ar crs "$entry_points" "$lib/dllcrt2.o" "$lib/crt2.o"
  printf '%s\n' "$lib/crtbegin.o" -Wl,--start-group "$entry_points"
  for name in "${NATIVE_LIBRARIES[@]}"; do printf '%s\n' "$lib/lib$name.a"; done
  printf '%s\n' -Wl,--end-group "$lib/crtend.o"
}

build() {
  local src=$1 build=$2 triple=$3 cpu=$4 arch_cflags=$5 out=$6 cflags link_args
  shift 6
  read -ra cflags <<<"$arch_cflags $GE_CFLAGS"
  link_args=(-s "$@")
  [[ " ${cflags[*]} " != *" -marm64x "* ]] || link_args+=(-marm64x)
  mkdir -p "$build" "$out"
  cat >"$build.cross" <<EOF
[binaries]
ar = '$triple-ar'
c = '$triple-clang'
cpp = '$triple-clang++'
windres = '$triple-windres'
strip = '$triple-strip'
pkgconfig = 'false'

[properties]
needs_exe_wrapper = true

[built-in options]
c_args = $(meson_list "${cflags[@]}")
cpp_args = $(meson_list "${cflags[@]}")
c_link_args = $(meson_list "${link_args[@]}")
cpp_link_args = $(meson_list "${link_args[@]}")

[host_machine]
system = 'windows'
cpu_family = '$cpu'
cpu = '$cpu'
endian = 'little'
EOF
  meson setup --wipe --buildtype=plain --cross-file "$build.cross" "$build" "$src"
  grep -q -- '-static ' "$build/build.ninja" || { echo "$build: meson dropped DXVK's -static" >&2; exit 1; }
  ninja -C "$build" -j"$JOBS"
  find "$build/src" -name '*.dll' -exec cp -t "$out" {} +
}

VARIANT="${1:-}"
case "$VARIANT" in patched|plain) ;; *) usage ;; esac

OUT="$CACHE/out/dxvk-$VARIANT"
SRC="$CACHE/dxvk-$VARIANT"
mkdir -p "$OUT"
fetch_toolchain
PATH="$CACHE/$LLVM_MINGW/bin:$PATH"
fetch_source https://github.com/doitsujin/dxvk.git "$DXVK_COMMIT" "$SRC"
mapfile -t patches < <(fetch_ge_patches)
[ "$VARIANT" = plain ] || patches+=("$PATCHES"/0*.patch)
apply_patches "$SRC" "${patches[@]}"
mapfile -t native < <(native_link_args)
build "$SRC" "$CACHE/build-dxvk-$VARIANT-arm64x" arm64ec-w64-mingw32 aarch64 "$GE_ARM64_CFLAGS -marm64x" \
  "$OUT/aarch64-windows" "${native[@]}"
build "$SRC" "$CACHE/build-dxvk-$VARIANT-i386" i686-w64-mingw32 x86 \
  "-mstackrealign -march=nocona -mtune=core-avx2 -mfpmath=sse" "$OUT/i386-windows"
sha256sum "$OUT"/*/*.dll
