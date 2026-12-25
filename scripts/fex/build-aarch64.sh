#!/bin/bash
set -euo pipefail

REPO="$(cd "$(dirname "$0")/../.." && pwd)"
ASSETS="$REPO/app/src/main/assets/fex"
CACHE="${XDG_CACHE_HOME:-$HOME/.cache}/oma-fex-build"
ROOT="$CACHE/root"
COMMIT=$(sed -n 's/^COMMIT=//p' "$ASSETS/install.sh")
JOBS="${FEX_JOBS:-$(($(nproc) / 2))}"
CPU="${FEX_CPU:-armv8.2-a+crypto+rcpc+dotprod}"
ARCH_ISO=https://geo.mirror.pkgbuild.com/iso/latest
ARCH_BOOTSTRAP=archlinux-bootstrap-x86_64.tar.zst

usage() {
  cat >&2 <<EOF
scripts/fex/build-aarch64.sh: the patched FEX as a package for any arm64 phone, built on a PC.

  root    make the build container: Arch Linux, FEX's x86 RootFS and an ARM one to link against
  build   build FEX in it, write $CACHE/fex-prebuilt.tar.zst and print its checksum
  shell   open a shell in the container
  clean   delete the container

It needs no root. FEX_CPU picks what it is compiled for ($CPU), FEX_JOBS how many jobs run at once.
EOF
  exit 2
}

in_namespace() {
  unshare --map-auto --map-root-user --mount --pid --fork --propagation private "$@"
}

in_root() {
  # Linux mounts a proc in a user namespace only together with a new pid namespace.
  in_namespace bash -euc '
    root=$1 src=$2 assets=$3 scripts=$4; shift 4
    mount --bind "$root" "$root"
    mount -t proc proc "$root/proc"
    mount --rbind /dev "$root/dev"
    mkdir -p "$root/fex/src" "$root/fex/assets" "$root/fex/scripts"
    mount --bind "$src" "$root/fex/src"
    mount --bind -o ro "$assets" "$root/fex/assets"
    mount --bind -o ro "$scripts" "$root/fex/scripts"
    cp /etc/resolv.conf "$root/etc/resolv.conf"
    exec chroot "$root" /usr/bin/env -i HOME=/root PATH=/usr/bin TERM="${TERM:-dumb}" LANG=C.UTF-8 "$@"
  ' _ "$ROOT" "$CACHE/src" "$ASSETS" "$REPO/scripts/fex" "$@"
}

fetch_root() {
  [ ! -x "$ROOT/usr/bin/pacman" ] || return 0
  local archive="$CACHE/$ARCH_BOOTSTRAP" sha
  sha=$(curl -fsSL "$ARCH_ISO/sha256sums.txt" | sed -n "s/  $ARCH_BOOTSTRAP\$//p")
  echo "$sha  $archive" | sha256sum -c --status 2>/dev/null || curl -fL --retry 3 -o "$archive" "$ARCH_ISO/$ARCH_BOOTSTRAP"
  echo "$sha  $archive" | sha256sum -c --status || { echo "$archive: SHA256 mismatch" >&2; exit 1; }
  mkdir -p "$ROOT"
  in_namespace bsdtar -xpf "$archive" -C "$ROOT" --strip-components 1
}

fetch_source() {
  if [ ! -d "$CACHE/src/.git" ]; then
    git clone --filter=blob:none https://github.com/FEX-Emu/FEX.git "$CACHE/src"
  fi
  if ! git -C "$CACHE/src" rev-parse -q --verify "$COMMIT^{commit}" >/dev/null 2>&1; then
    git -C "$CACHE/src" fetch origin "$COMMIT"
  fi
  git -C "$CACHE/src" checkout -qf "$COMMIT"
  git -C "$CACHE/src" clean -fdq
  if [ ! -f "$CACHE/src/External/vixl/CMakeLists.txt" ]; then
    git -C "$CACHE/src" submodule update --init --recursive --depth 1
  fi
  git -C "$CACHE/src" submodule foreach --recursive git checkout -f -q .
  local patch
  for patch in "$ASSETS"/0*.patch; do
    git -C "$CACHE/src" apply "$patch"
  done
}

mkdir -p "$CACHE/src"
case "${1:-}" in
  root)
    fetch_root
    in_root sh /fex/scripts/container.sh root
    ;;
  build)
    fetch_source
    in_root sh /fex/scripts/container.sh build "$CPU" "$JOBS"
    cp "$ROOT/root/fex-prebuilt.tar.zst" "$ROOT/root/fex-prebuilt.tar.zst.sha256" "$CACHE/"
    cat "$CACHE/fex-prebuilt.tar.zst.sha256"
    ;;
  shell) in_root bash ;;
  clean) in_namespace rm -rf "$ROOT" ;;
  *) usage ;;
esac
