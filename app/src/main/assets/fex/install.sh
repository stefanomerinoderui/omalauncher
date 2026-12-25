#!/bin/sh
set -eu
HERE=$(cd "$(dirname "$0")" && pwd)
FEX_HOME="$HOME/.fex-emu"
COMMIT=9e48af430ede0a47ed31fad0d76e1aebe8e1549e
SRC="${FEX_SRC:-$HOME/.cache/omalauncher-fex/src}"
BUILD="${FEX_BUILD:-$HOME/.cache/omalauncher-fex/build}"
DEST="${FEX_DESTDIR:-}"
CFLAGS="${FEX_CFLAGS:--mcpu=native -O3}"
PREFIX="${FEX_PREFIX:-/usr}"
SHARE=/usr/local/share/omalauncher
MANIFEST="$SHARE/fex-files"
VERSION="$SHARE/fex-version"
PACKAGE="${FEX_PACKAGE:-$HOME/fex-prebuilt.tar.zst}"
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
  xargs sh "$HERE/fexpacman.sh" -Sy --needed --noconfirm < "$HERE/rootfs-packages"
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
  git -C "$SRC" clean -fdq
  git -C "$SRC" submodule update --init --recursive --depth 1
  git -C "$SRC" submodule foreach --recursive git checkout -f -q .
  for patch in "$HERE"/0*.patch; do
    git -C "$SRC" apply "$patch"
  done
}

version() {
  echo "$COMMIT"
  (cd "$HERE" && ls 0*.patch)
}

build() {
  [ -n "${FEX_SRC:-}" ] || fetch_source
  mkdir -p "$BUILD"
  toolchain 64 x86_64 "-target x86_64-linux-gnu -ffixed-r11"
  toolchain 32 i686 "-target i686-linux-gnu -msse2 -mfpmath=sse"
  cmake -S "$SRC" -B "$BUILD" -G Ninja \
    -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="$PREFIX" \
    -DCMAKE_C_COMPILER=clang -DCMAKE_CXX_COMPILER=clang++ \
    -DCMAKE_C_FLAGS="$CFLAGS" -DCMAKE_CXX_FLAGS="$CFLAGS" \
    -DBUILD_THUNKS=ON -DENABLE_CLANG_THUNKS=ON -DX86_DEV_ROOTFS="$ROOTFS" \
    -DX86_64_TOOLCHAIN_FILE="$BUILD/toolchain_x86_64.cmake" \
    -DX86_32_TOOLCHAIN_FILE="$BUILD/toolchain_x86_32.cmake" \
    -DBUILD_TESTING=OFF -DBUILD_FEXCONFIG=OFF -DENABLE_LTO=ON -DUSE_LINKER=lld -DENABLE_CCACHE=OFF \
    -DENABLE_OFFLINE_TELEMETRY=OFF -DENABLE_GDB_SYMBOLS=OFF \
    -DCMAKE_CXX_SCAN_FOR_MODULES=OFF ${FEX_CMAKE_ARGS:-}
  ninja -C "$BUILD" -j"$JOBS"
  DESTDIR="$DEST" ninja -C "$BUILD" install
  drop_code_cache
  if [ "$PREFIX" = /usr ]; then
    mkdir -p "$DEST$SHARE"
    sed 's|^/||' "$BUILD/install_manifest.txt" > "$DEST$MANIFEST"
    touch "$DEST$SHARE/fex-thunk-uuffff"
    version > "$DEST$VERSION"
  fi
  udev_shim
  peshare
  pack
  [ -n "${FEX_SRC:-}" ] || rm -rf "$HOME/.cache/omalauncher-fex"
}

drop_code_cache() {
  rm -rf "${XDG_CACHE_HOME:-$HOME/.cache}/fex-emu/DiskCache"*
}

pack() {
  (cd "$DEST/" && tar --zstd -cf "$PACKAGE" -T "$DEST$MANIFEST" usr/lib/fex-emu usr/share/fex-emu "${FEX_HOME#/}/udev-shim" "${FEX_HOME#/}/peshare" "${MANIFEST#/}" "${VERSION#/}" "${SHARE#/}/fex-thunk-uuffff")
  sha256sum "$PACKAGE" | cut -d ' ' -f 1 > "$PACKAGE.sha256"
}

prebuilt() {
  [ -f "$PACKAGE" ] || { echo "no $PACKAGE" >&2; exit 1; }
  if [ -f "$PACKAGE.sha256" ]; then
    echo "$(cut -d ' ' -f 1 "$PACKAGE.sha256")  $PACKAGE" | sha256sum -c --status || { echo "$PACKAGE doesn't match $PACKAGE.sha256: copy it again" >&2; exit 1; }
  fi
  tar --zstd -tf "$PACKAGE" | grep -qx 'usr/bin/FEX' || { echo "$PACKAGE has no usr/bin/FEX" >&2; exit 1; }
  rm -f "$VERSION"
  tar --zstd -xf "$PACKAGE" -C /
  drop_code_cache
}

remove() {
  if [ -f "$MANIFEST" ]; then
    while IFS= read -r file; do rm -f "/$file"; done < "$MANIFEST"
  fi
  rm -rf /usr/bin/FEX* /usr/lib/fex-emu /usr/share/fex-emu
  rm -rf "$MANIFEST" "$VERSION" "$SHARE/fex-thunk-uuffff" "$SHARE/x86" "$FEX_HOME/udev-shim" "$FEX_HOME/peshare" "$HOME/.cache/omalauncher-fex"
}

udev_shim() {
  mkdir -p "$DEST$FEX_HOME/udev-shim"
  clang -target x86_64-linux-gnu --sysroot="$ROOTFS" -fuse-ld=lld -shared -fPIC -O2 \
    -Wl,-soname,libudev.so.1 -o "$DEST$FEX_HOME/udev-shim/libudev.so.1" "$HERE/udev-shim.c"
}

peshare() {
  for gcc_dir in "$ROOTFS"/usr/lib/gcc/x86_64-pc-linux-gnu/*; do :; done
  mkdir -p "$DEST$FEX_HOME/peshare/lib" "$DEST$FEX_HOME/peshare/lib32"
  clang -target x86_64-linux-gnu --sysroot="$ROOTFS" --gcc-install-dir="$gcc_dir" -fuse-ld=lld -shared -fPIC -O2 \
    -o "$DEST$FEX_HOME/peshare/lib/libpeshare.so" "$HERE/peshare.c"
  clang -target i686-linux-gnu -m32 --sysroot="$ROOTFS" --gcc-install-dir="$gcc_dir" -fuse-ld=lld -shared -fPIC -O2 \
    -o "$DEST$FEX_HOME/peshare/lib32/libpeshare.so" "$HERE/peshare.c"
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
  prebuilt) prebuilt ;;
  config) config; sh "$HERE/fexlinks.sh" ;;
  remove) remove ;;
  *) echo "usage: $0 deps|rootfs|build|prebuilt|config|remove" >&2; exit 2 ;;
esac
