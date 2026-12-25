#!/bin/sh
set -eu
ARM=/arm
ARM_MIRROR='https://ca.us.mirror.archlinuxarm.org/$arch/$repo'
ARM_KEY=68B3537F39A313B3E574D06777193F152BDBE6A6
ARM_GPG=/root/arm-gpg
BUILD=/fex/build
NATIVE=/fex/native
MIRROR='https://geo.mirror.pkgbuild.com/$repo/os/$arch'

arm_config() {
  cat <<CONF
[options]
Architecture = aarch64
DisableSandbox
ParallelDownloads = 5
SigLevel = $1
[core]
Server = $ARM_MIRROR
[extra]
Server = $ARM_MIRROR
[alarm]
Server = $ARM_MIRROR
CONF
}

arm_pacman() {
  config=$1
  shift
  pacman --config "$config" --root "$ARM" --dbpath "$ARM/var/lib/pacman" --cachedir "$ARM/var/cache/pacman/pkg" \
    --gpgdir "$ARM_GPG" --noscriptlet --hookdir /nohooks --noconfirm "$@"
}

trust_arm_key() {
  [ ! -f "$ARM_GPG/trusted" ] || return 0
  mkdir -p "$ARM_GPG"
  chmod 700 "$ARM_GPG"
  arm_config Never > /root/arm-untrusted.conf
  arm_pacman /root/arm-untrusted.conf -Syw archlinuxarm-keyring
  mkdir -p /root/arm-keyring
  bsdtar -xf "$ARM"/var/cache/pacman/pkg/archlinuxarm-keyring-*.pkg.tar.?z -C /root/arm-keyring usr/share/pacman/keyrings/archlinuxarm.gpg
  key=/root/arm-keyring/usr/share/pacman/keyrings/archlinuxarm.gpg
  gpg --show-keys --with-colons "$key" | grep -q "^fpr:.*:$ARM_KEY:" || { echo "Arch Linux ARM's keyring lacks $ARM_KEY" >&2; exit 1; }
  pacman-key --gpgdir "$ARM_GPG" --init
  pacman-key --gpgdir "$ARM_GPG" --add "$key"
  pacman-key --gpgdir "$ARM_GPG" --lsign-key "$ARM_KEY"
  touch "$ARM_GPG/trusted"
}

root() {
  echo "Server = $MIRROR" > /etc/pacman.d/mirrorlist
  sed -i 's/^#*DownloadUser.*/DisableSandbox/; s/^CheckSpace/#CheckSpace/' /etc/pacman.conf
  if [ ! -f /etc/pacman.d/gnupg/trustdb.gpg ]; then
    pacman-key --init
    pacman-key --populate archlinux
  fi
  pacman -Syu --needed --noconfirm git cmake ninja clang lld llvm python python-packaging pkgconf openssl
  sh /fex/assets/install.sh rootfs
  mkdir -p "$ARM/var/lib/pacman" "$ARM/var/cache/pacman/pkg" /nohooks
  trust_arm_key
  arm_config "Required DatabaseOptional" > /root/arm.conf
  arm_pacman /root/arm.conf -Sy --needed filesystem glibc gcc gcc-libs linux-api-headers libglvnd mesa vulkan-headers vulkan-icd-loader \
    wayland libx11 libxcb libxrandr libxrender libdrm alsa-lib libxshmfence openssl
  rm -rf "$ARM"/var/cache/pacman/pkg/*
}

arm_toolchain() {
  cat > "$BUILD/toolchain_arm.cmake" <<CMAKE
set(CMAKE_SYSTEM_NAME Linux)
set(CMAKE_SYSTEM_PROCESSOR aarch64)
set(CMAKE_SYSROOT $ARM)
set(CMAKE_C_COMPILER clang)
set(CMAKE_CXX_COMPILER clang++)
set(CMAKE_ASM_COMPILER clang)
set(CMAKE_C_COMPILER_TARGET aarch64-unknown-linux-gnu)
set(CMAKE_CXX_COMPILER_TARGET aarch64-unknown-linux-gnu)
set(CMAKE_ASM_COMPILER_TARGET aarch64-unknown-linux-gnu)
set(CMAKE_C_FLAGS_INIT "--gcc-install-dir=$1")
set(CMAKE_CXX_FLAGS_INIT "--gcc-install-dir=$1")
set(CMAKE_EXE_LINKER_FLAGS_INIT "-fuse-ld=lld --gcc-install-dir=$1")
set(CMAKE_MODULE_LINKER_FLAGS_INIT "-fuse-ld=lld --gcc-install-dir=$1")
set(CMAKE_SHARED_LINKER_FLAGS_INIT "-fuse-ld=lld --gcc-install-dir=$1")
set(CMAKE_FIND_ROOT_PATH_MODE_PROGRAM NEVER)
set(CMAKE_FIND_ROOT_PATH_MODE_LIBRARY ONLY)
set(CMAKE_FIND_ROOT_PATH_MODE_INCLUDE ONLY)
set(CMAKE_FIND_ROOT_PATH_MODE_PACKAGE ONLY)
set(ENV{PKG_CONFIG_SYSROOT_DIR} $ARM)
set(ENV{PKG_CONFIG_LIBDIR} $ARM/usr/lib/pkgconfig:$ARM/usr/share/pkgconfig)
CMAKE
}

native_thunkgen() {
  for x86_gcc in /root/.fex-emu/RootFS/Arch/usr/lib/gcc/x86_64-pc-linux-gnu/*; do :; done
  python3 - "$2" "$x86_gcc" <<'PY'
import pathlib, sys
arm_gcc, x86_gcc = sys.argv[1], sys.argv[2]
p = pathlib.Path("/fex/src/ThunkLibs/Generator/main.cpp")
s = p.read_text()
old_x86 = '    Args.push_back("-idirafter");\n    Args.push_back("/usr/include/");'
new_x86 = (
    '    for (auto& Arg : Args) {\n'
    '      if (Arg.rfind("-isystem/arm/", 0) == 0) Arg = "-isystem" + x86_rootfs + Arg.substr(12);\n'
    '    }\n'
    f'    Args.push_back("--gcc-install-dir={x86_gcc}");\n'
    '    Args.push_back("-idirafter");\n'
    '    Args.push_back("/arm/usr/include/");'
)
old_host = 'AdjustedArgs.push_back("-DIS_HOST_THUNKGEN_PASS");'
new_host = (
    old_host
    + '\n    if (target_abi == "-host") {'
    + '\n      AdjustedArgs.push_back("--target=aarch64-unknown-linux-gnu");'
    + '\n      AdjustedArgs.push_back("--sysroot=/arm");'
    + f'\n      AdjustedArgs.push_back("--gcc-install-dir={arm_gcc}");'
    + '\n    }'
)
assert old_x86 in s and old_host in s
p.write_text(s.replace(old_x86, new_x86, 1).replace(old_host, new_host, 1))
hp = pathlib.Path("/fex/src/ThunkLibs/HostLibs/CMakeLists.txt")
hs = hp.read_text()
old_rm = "list(REMOVE_ITEM PKG_INCLUDE_DIRS /usr/include)"
assert old_rm in hs
hp.write_text(hs.replace(old_rm, "list(REMOVE_ITEM PKG_INCLUDE_DIRS /usr/include ${CMAKE_SYSROOT}/usr/include)", 1))
PY
  rm -rf "$NATIVE"
  mkdir -p "$NATIVE/source"
  cat > "$NATIVE/source/CMakeLists.txt" <<CMAKE
cmake_minimum_required(VERSION 3.20)
project(thunkgen C CXX)
set(CMAKE_CXX_STANDARD 20)
add_subdirectory(/fex/src/External/fmt fmt)
add_subdirectory(/fex/src/ThunkLibs/Generator generator)
CMAKE
  cmake -S "$NATIVE/source" -B "$NATIVE" -G Ninja -DCMAKE_BUILD_TYPE=Release -DCMAKE_C_COMPILER=clang -DCMAKE_CXX_COMPILER=clang++
  ninja -C "$NATIVE" -j"$1" thunkgen
  cat > /fex/src/ThunkLibs/Generator/CMakeLists.txt <<CMAKE
add_executable(thunkgen IMPORTED GLOBAL)
set_target_properties(thunkgen PROPERTIES IMPORTED_LOCATION $NATIVE/generator/thunkgen)
CMAKE
}

build() {
  rm -rf "$BUILD" /fex/dest
  mkdir -p "$BUILD"
  for arm_gcc in "$ARM"/usr/lib/gcc/aarch64-unknown-linux-gnu/*; do :; done
  native_thunkgen "$2" "$arm_gcc"
  arm_toolchain "$arm_gcc"
  FEX_CMAKE_ARGS="-DCMAKE_TOOLCHAIN_FILE=$BUILD/toolchain_arm.cmake" FEX_CFLAGS="-march=$1 -O3 --gcc-install-dir=$arm_gcc" \
    FEX_SRC=/fex/src FEX_BUILD="$BUILD" FEX_DESTDIR=/fex/dest FEX_JOBS="$2" sh /fex/assets/install.sh build
}

case "${1:-}" in
  root) root ;;
  build) build "$2" "$3" ;;
  *) echo "usage: $0 root|build <cpu> <jobs>" >&2; exit 2 ;;
esac
