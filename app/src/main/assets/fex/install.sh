#!/bin/sh
set -eu
HERE=$(cd "$(dirname "$0")" && pwd)
FEX_HOME="$HOME/.fex-emu"
COMMIT=9e48af430ede0a47ed31fad0d76e1aebe8e1549e
SRC="$HOME/.cache/omalauncher-fex/src"
BUILD="$HOME/.cache/omalauncher-fex/build"
PREFIX="${FEX_PREFIX:-/usr}"
JOBS="${FEX_JOBS:-4}"

rootfs_name() {
  name=$(sed -n 's/.*"RootFS"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' "$FEX_HOME/Config.json" 2>/dev/null | head -n 1)
  echo "${name:-Arch}"
}

ROOTFS="$FEX_HOME/RootFS/$(rootfs_name)"

deps() {
  pacman -S --needed --noconfirm git cmake ninja clang lld llvm python python-packaging
  [ -f /usr/share/pacman/keyrings/archlinux.gpg ] || pacman -S --needed --noconfirm archlinux-keyring
}

rootfs() {
  mkdir -p "$FEX_HOME"
  if [ ! -f "$FEX_HOME/pacman-fex.conf" ]; then
    cat > "$FEX_HOME/pacman-fex.conf" <<'CONF'
[options]
Architecture = x86_64
DisableSandbox
DisableDownloadTimeout
ParallelDownloads = 5
SigLevel = Required DatabaseOptional
LocalFileSigLevel = Optional

[core]
Server = https://geo.mirror.pkgbuild.com/$repo/os/$arch

[extra]
Server = https://geo.mirror.pkgbuild.com/$repo/os/$arch

[multilib]
Server = https://geo.mirror.pkgbuild.com/$repo/os/$arch
CONF
  fi
  if [ ! -f "$FEX_HOME/pacman-gpg/trustdb.gpg" ]; then
    pacman-key --gpgdir "$FEX_HOME/pacman-gpg" --init
    pacman-key --gpgdir "$FEX_HOME/pacman-gpg" --populate archlinux
  fi
  sh "$HERE/fexpacman.sh" -Sy --needed --noconfirm \
    filesystem glibc lib32-glibc gcc-libs lib32-gcc-libs bash coreutils \
    gcc vulkan-headers wayland lib32-wayland libx11 lib32-libx11 libxcb libdrm lib32-libdrm \
    mesa libglvnd alsa-lib lib32-alsa-lib libxshmfence
}

toolchain() {
  for gcc_dir in "$ROOTFS"/usr/lib/gcc/x86_64-pc-linux-gnu/*; do :; done
  cat > "$BUILD/toolchain_x86_$1.cmake" <<CMAKE
set(CMAKE_SYSTEM_PROCESSOR $2)
set(CMAKE_EXE_LINKER_FLAGS_INIT "-fuse-ld=lld")
set(CMAKE_MODULE_LINKER_FLAGS_INIT "-fuse-ld=lld")
set(CMAKE_SHARED_LINKER_FLAGS_INIT "-fuse-ld=lld")
set(CMAKE_C_COMPILER clang)
set(CMAKE_CXX_COMPILER clang++)
set(CLANG_FLAGS "$3 --sysroot=$ROOTFS --gcc-install-dir=$gcc_dir")
set(CMAKE_C_FLAGS "\${CMAKE_C_FLAGS} \${CLANG_FLAGS}")
set(CMAKE_CXX_FLAGS "\${CMAKE_CXX_FLAGS} \${CLANG_FLAGS}")
set(CMAKE_EXE_LINKER_FLAGS_INIT "\${CMAKE_EXE_LINKER_FLAGS_INIT} \${CLANG_FLAGS}")
set(CMAKE_SHARED_LINKER_FLAGS_INIT "\${CMAKE_SHARED_LINKER_FLAGS_INIT} \${CLANG_FLAGS}")
CMAKE
}

fetch_source() {
  if [ ! -d "$SRC/.git" ]; then
    mkdir -p "$(dirname "$SRC")"
    git clone --filter=blob:none https://github.com/FEX-Emu/FEX.git "$SRC"
  fi
  git -C "$SRC" fetch origin "$COMMIT"
  git -C "$SRC" checkout -f "$COMMIT"
  git -C "$SRC" submodule update --init --recursive --depth 1
  git -C "$SRC" submodule foreach --recursive git checkout -f -q .
  for patch in "$HERE"/0*.patch; do
    git -C "$SRC" apply "$patch"
  done
}

build() {
  fetch_source
  mkdir -p "$BUILD"
  toolchain 64 x86_64 "-target x86_64-linux-gnu -ffixed-r11"
  toolchain 32 i686 "-target i686-linux-gnu -msse2 -mfpmath=sse"
  cmake -S "$SRC" -B "$BUILD" -G Ninja \
    -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="$PREFIX" \
    -DCMAKE_C_COMPILER=clang -DCMAKE_CXX_COMPILER=clang++ \
    -DCMAKE_C_FLAGS="-mcpu=native -O3" -DCMAKE_CXX_FLAGS="-mcpu=native -O3" \
    -DBUILD_THUNKS=ON -DENABLE_CLANG_THUNKS=ON -DX86_DEV_ROOTFS="$ROOTFS" \
    -DX86_64_TOOLCHAIN_FILE="$BUILD/toolchain_x86_64.cmake" \
    -DX86_32_TOOLCHAIN_FILE="$BUILD/toolchain_x86_32.cmake" \
    -DBUILD_TESTING=OFF -DBUILD_FEXCONFIG=OFF -DENABLE_LTO=OFF -DENABLE_CCACHE=OFF \
    -DCMAKE_CXX_SCAN_FOR_MODULES=OFF
  ninja -C "$BUILD" -j"$JOBS"
  ninja -C "$BUILD" install
  if [ "$PREFIX" = /usr ]; then
    mkdir -p /usr/local/share/omalauncher
    touch /usr/local/share/omalauncher/fex-thunk-uuffff
  fi
  udev_shim
}

udev_shim() {
  mkdir -p "$FEX_HOME/udev-shim"
  clang -target x86_64-linux-gnu --sysroot="$ROOTFS" -fuse-ld=lld -shared -fPIC -O2 \
    -Wl,-soname,libudev.so.1 -o "$FEX_HOME/udev-shim/libudev.so.1" "$HERE/udev-shim.c"
}

config() {
  [ -f "$FEX_HOME/Config.json" ] && return 0
  cat > "$FEX_HOME/Config.json" <<JSON
{
  "Config": {
    "RootFS": "$(rootfs_name)"
  },
  "ThunksDB": {
    "Vulkan": 1,
    "WaylandClient": 1
  }
}
JSON
}

case "${1:-}" in
  deps) deps ;;
  rootfs) rootfs ;;
  build) build ;;
  config) config ;;
  *) echo "usage: $0 deps|rootfs|build|config" >&2; exit 2 ;;
esac
