#!/bin/bash
set -euo pipefail

# shellcheck source=scripts/proton-arm64/common.sh
. "$(dirname "$0")/common.sh"
PATCHES="$REPO/patches/proton-arm64/fex"
FEX_COMMIT=1a5f14aa06f4afc078faaf7ac24455f6da3680b3
FEX_VERSION=FEX-2612

usage() {
  cat >&2 <<EOF
scripts/proton-arm64/build-fex.sh: FEX for the ARM64 build of GE-Proton11-20, built on a PC.

  patched   with patches/proton-arm64/fex
  plain     as GE-Proton builds it, to compare with

Writes libarm64ecfex.dll and libwow64fex.dll to $CACHE/out/<patched|plain>.
JOBS picks how many jobs run at once ($JOBS).
EOF
  exit 2
}

apply_patches() {
  local patch
  for patch in "$PATCHES"/0*.patch; do
    GIT_COMMITTER_NAME=build-fex.sh GIT_COMMITTER_EMAIL=build-fex.sh@invalid \
      git -C "$1" am --keep-non-patch --committer-date-is-author-date --no-gpg-sign -q "$patch"
  done
}

build() {
  local src=$1 build=$2 triple=$3 library=$4 out=$5 hash
  hash=$(git -C "$src" rev-parse --short=7 HEAD)
  CFLAGS="$COMMON_CFLAGS" CXXFLAGS="$COMMON_CFLAGS" cmake -S "$src" -B "$build" -G Ninja \
    -DCMAKE_TOOLCHAIN_FILE="$src/Data/CMake/toolchain_mingw.cmake" -DMINGW_TRIPLE="$triple" \
    -DCMAKE_BUILD_TYPE=Release -DENABLE_FEXCORE_PROFILER=True -DENABLE_LTO=False -DBUILD_TESTING=False \
    -DTUNE_CPU=none -DRANGES_NATIVE=OFF -DBUILD_STEAM_SUPPORT=True \
    -DOVERRIDE_VERSION="$FEX_VERSION-g$hash" -DOVERRIDE_HASH="$hash"
  ninja -C "$build" -j"$JOBS"
  llvm-objcopy --strip-debug "$(find "$build" -name "$library" -print -quit)" "$out/$library"
}

VARIANT="${1:-}"
case "$VARIANT" in patched|plain) ;; *) usage ;; esac

mkdir -p "$CACHE/out/$VARIANT"
fetch_toolchain
PATH="$CACHE/$LLVM_MINGW/bin:$PATH"
SRC="$CACHE/fex-$VARIANT"
fetch_source https://github.com/FEX-Emu/FEX.git "$FEX_COMMIT" "$SRC"
[ "$VARIANT" = plain ] || apply_patches "$SRC"
COMMON_CFLAGS="$GE_ARM64_CFLAGS $GE_CFLAGS"
build "$SRC" "$CACHE/build-$VARIANT-arm64ec" arm64ec-w64-mingw32 libarm64ecfex.dll "$CACHE/out/$VARIANT"
build "$SRC" "$CACHE/build-$VARIANT-wow64" aarch64-w64-mingw32 libwow64fex.dll "$CACHE/out/$VARIANT"
sha256sum "$CACHE/out/$VARIANT"/*.dll
