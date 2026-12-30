#!/bin/bash
set -euo pipefail

REPO="$(cd "$(dirname "$0")/../.." && pwd)"
PATCHES="$REPO/patches/proton-arm64/fex"
CACHE="${XDG_CACHE_HOME:-$HOME/.cache}/oma-proton-arm64"
FEX_COMMIT=1a5f14aa06f4afc078faaf7ac24455f6da3680b3
FEX_VERSION=FEX-2612
LLVM_MINGW=llvm-mingw-20260721-ucrt-ubuntu-22.04-x86_64
LLVM_MINGW_URL="https://github.com/mstorsjo/llvm-mingw/releases/download/20260721/$LLVM_MINGW.tar.xz"
LLVM_MINGW_SHA256=4a9fd7ac5bda8a0a514f33c4ad7864a76e58c56ed958be18221c5ca0ac0a2b10
JOBS="${JOBS:-$(($(nproc) / 2))}"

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

fetch_toolchain() {
  [ ! -x "$CACHE/$LLVM_MINGW/bin/arm64ec-w64-mingw32-clang" ] || return 0
  local archive="$CACHE/$LLVM_MINGW.tar.xz"
  curl -fL --retry 3 -o "$archive" "$LLVM_MINGW_URL"
  echo "$LLVM_MINGW_SHA256  $archive" | sha256sum -c --status || { echo "$archive: SHA256 mismatch" >&2; exit 1; }
  tar -C "$CACHE" -xf "$archive"
  rm "$archive"
}

fetch_source() {
  local src=$1
  if [ ! -d "$src/.git" ]; then
    git clone --filter=blob:none --no-checkout https://github.com/FEX-Emu/FEX.git "$src"
  fi
  if ! git -C "$src" cat-file -e "$FEX_COMMIT^{commit}" 2>/dev/null; then
    git -C "$src" fetch origin "$FEX_COMMIT"
  fi
  git -C "$src" checkout -qf --detach "$FEX_COMMIT"
  git -C "$src" clean -fdq
  git -C "$src" submodule update --init --recursive --depth 1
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
fetch_source "$SRC"
[ "$VARIANT" = plain ] || apply_patches "$SRC"
COMMON_CFLAGS="-march=armv8.2-a -mtune=cortex-x3 -O2 -fwrapv -fno-strict-aliasing -ffunction-sections -fdata-sections -fno-omit-frame-pointer -ffile-prefix-map=$CACHE=."
build "$SRC" "$CACHE/build-$VARIANT-arm64ec" arm64ec-w64-mingw32 libarm64ecfex.dll "$CACHE/out/$VARIANT"
build "$SRC" "$CACHE/build-$VARIANT-wow64" aarch64-w64-mingw32 libwow64fex.dll "$CACHE/out/$VARIANT"
sha256sum "$CACHE/out/$VARIANT"/*.dll
