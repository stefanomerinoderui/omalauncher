#!/bin/sh
set -eu
case "${1:-}" in
  -h|--help)
    cat >&2 <<EOF
usage: fexsteam [install | steam arguments]
Installs or starts the x86 Linux Steam client through FEX on Xwayland (:0).
EOF
    exit 0
    ;;
esac

FEX_HOME="$HOME/.fex-emu"
ELF_AARCH64=183
SYSTEM="${FEXSTEAM_SYSTEM:-}"
LSOF_WRAPPER="${FEXSTEAM_LSOF_WRAPPER:-/usr/local/bin/lsof}"
LSOF_BIN="${LSOF_SHIM_BIN:-/usr/local/lib/omalauncher/lsof}"
DIRECT="$FEX_HOME/steam-runtime-direct"
SHIM="$FEX_HOME/shim"
APPLICATIONS="$HOME/.local/share/applications"
rootfs=$(sed -n 's/.*"RootFS"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' "$FEX_HOME/Config.json" 2>/dev/null | head -n 1)
ROOTFS="$FEX_HOME/RootFS/${rootfs:-Arch}"

write_if_changed() {
  dest=$1
  mode=$2
  tmp="$dest.new.$$"
  cat > "$tmp"
  if cmp -s "$tmp" "$dest" 2>/dev/null; then
    rm -f "$tmp"
  else
    chmod "$mode" "$tmp"
    mv -f "$tmp" "$dest"
  fi
}

write_container() {
  mkdir -p "$DIRECT"
  write_if_changed "$DIRECT/srt-client-container" 755 <<'CONTAINER'
#!/bin/bash
here=$(cd "$(dirname "$0")" && pwd)
fex_home=$(cd "$here/.." && pwd)
name=$(sed -n 's/.*"RootFS"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' "$fex_home/Config.json" 2>/dev/null | head -n 1)
rootfs="$fex_home/RootFS/${name:-Arch}"
shopt -s nullglob
platforms=("$HOME"/.local/share/Steam/steamrt64/pv-runtime/steam-runtime-steamrt/steamrt3c_platform_*/files/lib/x86_64-linux-gnu)
shopt -u nullglob
if [ ${#platforms[@]} -gt 0 ]; then
  runtime="${platforms[${#platforms[@]}-1]}"
  if [ "$(readlink "$here/lib/.runtime" 2>/dev/null || true)" != "$runtime" ]; then
    rm -rf "$here/lib"
    mkdir -p "$here/lib"
    for lib in "$runtime"/*.so.*; do
      [ -e "$lib" ] || continue
      base=${lib##*/}
      major=${base#*.so.}
      soname=${base%%.so.*}.so.${major%%.*}
      [ -e "$rootfs/usr/lib/$soname" ] || ln -sf "$lib" "$here/lib/$soname"
    done
    ln -s "$runtime" "$here/lib/.runtime"
  fi
  export LD_LIBRARY_PATH="${LD_LIBRARY_PATH:+$LD_LIBRARY_PATH:}$here/lib"
fi
export BASH_ENV="$here/webhelper-args.sh"
while [ $# -gt 0 ] && [ "$1" != -- ]; do shift; done
[ $# -eq 0 ] || shift
if [ "${GALLIUM_DRIVER:-}" = zink ] && ! grep -q '^0006-' "${FEXSTEAM_SYSTEM:-}/usr/local/share/omalauncher/fex-version" 2>/dev/null; then
  export LD_PRELOAD="${LD_PRELOAD:+$LD_PRELOAD:}libvulkan.so.1"
fi
exec "$@"
CONTAINER
  [ "$(readlink "$DIRECT/_v2-entry-point" 2>/dev/null || true)" = "srt-client-container" ] || ln -sfn srt-client-container "$DIRECT/_v2-entry-point"

  write_if_changed "$DIRECT/webhelper-args.sh" 644 <<'ARGS'
case $0 in
  *steamwebhelper.sh)
    unset BASH_ENV
    for arg; do
      shift
      case $arg in --disable-features=*) arg=$arg,UseDMSAAForTiles ;; esac
      set -- "$@" "$arg"
    done
    unset arg
    set -- "$@" --no-zygote --disable-angle-features=supportsDepthStencilResolve --gpu-rasterization-msaa-sample-count=0 ;;
esac
ARGS
}

write_id_shim() {
  mkdir -p "$SHIM"
  write_if_changed "$SHIM/id" 755 <<'SHIM'
#!/bin/sh
case "$*:$#" in
  -u:1|-ru:1|-ur:1) echo 1000; exit 0 ;;
esac
exec /usr/bin/id "$@"
SHIM
}

link_steam_lib() {
  [ -d "$ROOTFS/usr/lib/steam" ] || return 0
  target="$SYSTEM/usr/lib/steam"
  [ "$(readlink "$target" 2>/dev/null || true)" = "$ROOTFS/usr/lib/steam" ] && return 0
  if [ ! -e "$target" ] || [ -L "$target" ]; then
    mkdir -p "$(dirname "$target")"
    ln -sfn "$ROOTFS/usr/lib/steam" "$target"
  fi
}

is_native_lsof() {
  machine=$(od -An -tu1 -j18 -N1 "$1" 2>/dev/null | tr -d ' ')
  [ "$machine" = "$ELF_AARCH64" ] || grep -aq "lsof: %s isn't installed" "$1"
}

install_lsof() {
  if [ ! -x "$LSOF_BIN" ] && [ -f "$LSOF_WRAPPER" ]; then
    LSOF_BUILD_ONLY=1 sh "$LSOF_WRAPPER" || true
  fi
  [ -x "$LSOF_BIN" ] || { echo "fexsteam: couldn't build lsof (pacman -S clang)" >&2; exit 1; }
  guest_lsof="$ROOTFS/usr/bin/lsof"
  mkdir -p "$(dirname "$guest_lsof")"
  if [ -e "$guest_lsof" ] && ! is_native_lsof "$guest_lsof"; then
    mv -f "$guest_lsof" "$guest_lsof.real"
  fi
  cmp -s "$LSOF_BIN" "$guest_lsof" || install -m 755 "$LSOF_BIN" "$guest_lsof"
}

write_desktop_entry() {
  if [ -f "$APPLICATIONS/steam.desktop" ] || [ -f "$APPLICATIONS/steam-fex.desktop" ]; then
    return 0
  fi
  mkdir -p "$APPLICATIONS"
  cat > "$APPLICATIONS/steam.desktop" <<'DESKTOP'
[Desktop Entry]
Type=Application
Name=Steam
Exec=fexsteam
Icon=steam
Terminal=false
Categories=Network;FileTransfer;Game;
StartupWMClass=steam
X-Omalauncher-FexCache=true
DESKTOP
}

setup() {
  write_container
  write_id_shim
  link_steam_lib
  install_lsof
  write_desktop_entry
}

install_steam() {
  if ! command -v cc >/dev/null 2>&1 && ! command -v clang >/dev/null 2>&1 && ! command -v gcc >/dev/null 2>&1; then
    pacman -S --needed --noconfirm clang
  fi
  fexpacman -S --needed --noconfirm steam ttf-liberation lsof
  setup
}

if [ "${1:-}" = install ]; then
  install_steam
  exit 0
fi

if [ ! -f "$ROOTFS/usr/bin/steam" ]; then
  echo "fexsteam: steam isn't in the x86_64 system: fexsteam install" >&2
  exit 1
fi

setup

default_gpu() {
  if [ -n "${VK_DRIVER_FILES:-${VK_ICD_FILENAMES:-}}" ]; then
    echo vulkan
  else
    echo off
  fi
}

gpu=$(cat "$FEX_HOME/steam-gpu" 2>/dev/null || true)
unset LD_PRELOAD WAYLAND_DISPLAY SDL_VIDEODRIVER QT_QPA_PLATFORM GDK_BACKEND
unset MESA_LOADER_DRIVER_OVERRIDE LIBGL_DRIVERS_PATH __EGL_VENDOR_LIBRARY_FILENAMES
export DISPLAY="${DISPLAY:-:0}"
export PATH="$SHIM:$PATH"
export STEAM_RUNTIME_STEAMRT="$DIRECT"
export SDL_VIDEO_X11_SCALING_FACTOR="${SDL_VIDEO_X11_SCALING_FACTOR:-2}"

case "${gpu:-$(default_gpu)}" in
  off)
    unset VK_ICD_FILENAMES VK_DRIVER_FILES
    if [ -z "${FEX_THUNKCONFIG:-}" ]; then
      export FEX_THUNKCONFIG="$FEX_HOME/steam-cpu-thunks.json"
      printf '%s\n' '{"ThunksDB":{"Vulkan":0,"WaylandClient":0}}' | write_if_changed "$FEX_THUNKCONFIG" 644
    fi
    export LIBGL_ALWAYS_SOFTWARE=1 GALLIUM_DRIVER=llvmpipe LP_NUM_THREADS=2
    set -- -cef-disable-gpu "$@"
    ;;
  *)
    if [ -z "${FEX_THUNKCONFIG:-}" ]; then
      export FEX_THUNKCONFIG="$FEX_HOME/webkit-thunks.json"
      printf '%s\n' '{"ThunksDB":{"Vulkan":1,"WaylandClient":0}}' | write_if_changed "$FEX_THUNKCONFIG" 644
    fi
    export GALLIUM_DRIVER=zink
    set -- -cef-force-gpu -cef-use-vulkan "$@"
    ;;
esac

export FEX_VECTORTSOENABLED="${FEX_VECTORTSOENABLED:-0}"
export FEX_MEMCPYSETTSOENABLED="${FEX_MEMCPYSETTSOENABLED:-0}"
export FEX_HALFBARRIERTSOENABLED="${FEX_HALFBARRIERTSOENABLED:-1}"

exec FEX /bin/sh /usr/bin/steam -no-cef-sandbox -cef-disable-hang-timeouts "$@"
