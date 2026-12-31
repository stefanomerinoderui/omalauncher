# shellcheck shell=bash disable=SC2034
REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
CACHE="${XDG_CACHE_HOME:-$HOME/.cache}/oma-proton-arm64"
LLVM_MINGW=llvm-mingw-20260721-ucrt-ubuntu-22.04-x86_64
LLVM_MINGW_URL="https://github.com/mstorsjo/llvm-mingw/releases/download/20260721/$LLVM_MINGW.tar.xz"
LLVM_MINGW_SHA256=4a9fd7ac5bda8a0a514f33c4ad7864a76e58c56ed958be18221c5ca0ac0a2b10
JOBS="${JOBS:-$(($(nproc) / 2))}"
GE_CFLAGS="-O2 -fwrapv -fno-strict-aliasing -ffunction-sections -fdata-sections -fno-omit-frame-pointer -ffile-prefix-map=$CACHE=."
GE_ARM64_CFLAGS="-march=armv8.2-a -mtune=cortex-x3"

fetch_toolchain() {
  [ ! -x "$CACHE/$LLVM_MINGW/bin/arm64ec-w64-mingw32-clang" ] || return 0
  local archive="$CACHE/$LLVM_MINGW.tar.xz"
  curl -fL --retry 3 -o "$archive" "$LLVM_MINGW_URL"
  echo "$LLVM_MINGW_SHA256  $archive" | sha256sum -c --status || { echo "$archive: SHA256 mismatch" >&2; exit 1; }
  tar -C "$CACHE" -xf "$archive"
  rm "$archive"
}

fetch_source() {
  local url=$1 commit=$2 src=$3
  if [ ! -d "$src/.git" ]; then
    git clone --filter=blob:none --no-checkout "$url" "$src"
  fi
  if ! git -C "$src" cat-file -e "$commit^{commit}" 2>/dev/null; then
    git -C "$src" fetch origin "$commit"
  fi
  git -C "$src" checkout -qf --detach "$commit"
  git -C "$src" clean -fdq
  git -C "$src" submodule update --init --recursive --depth 1
}
