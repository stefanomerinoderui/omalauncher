#!/bin/sh
set -eu
if [ $# -eq 0 ]; then
  echo "usage: fexwebkit <x86_64 program> [arguments]" >&2
  echo "Runs an x86_64 WebKitGTK app with this system's own WebKit drawing its pages." >&2
  exit 2
fi
FEX_HOME="$HOME/.fex-emu"
PACKAGE=webkit2gtk-4.1
SYSTEM="${FEXWEBKIT_SYSTEM:-}"
NATIVE="$FEX_HOME/native/webkit"
rootfs=$(sed -n 's/.*"RootFS"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' "$FEX_HOME/Config.json" 2>/dev/null | head -n 1)
ROOTFS="$FEX_HOME/RootFS/${rootfs:-Arch}"

webkit_version() {
  for entry in "$1/var/lib/pacman/local/$PACKAGE"-[0-9]*; do
    [ -d "$entry" ] || return 0
    entry=${entry##*/"$PACKAGE"-}
    echo "${entry%-*}"
    return 0
  done
}

is_hook() {
  [ "$(head -c 2 "$1")" = "#!" ]
}

hook() {
  cat <<HOOK
#!/bin/sh
case "\${WEBKIT_NATIVE_GL:-}" in
  llvmpipe)
    export GALLIUM_DRIVER=llvmpipe LIBGL_ALWAYS_SOFTWARE=1
    export __EGL_VENDOR_LIBRARY_FILENAMES=/usr/share/glvnd/egl_vendor.d/50_mesa.json
    ;;
  gpu)
    unset LIBGL_ALWAYS_SOFTWARE
    export GALLIUM_DRIVER=zink MESA_LOADER_DRIVER_OVERRIDE=zink WEBKIT_USE_SKIA_FOR_COMPOSITION=1
    export __EGL_VENDOR_LIBRARY_FILENAMES="\$WEBKIT_NATIVE_EGL_VENDOR" LIBGL_DRIVERS_PATH="\$WEBKIT_NATIVE_GL_DRIVERS"
    export PANVK_DEBUG="\${PANVK_DEBUG:+\$PANVK_DEBUG,}force_simultaneous"
    ;;
  *)
    exec "\$0.x86" "\$@"
    ;;
esac
fast_lane="\${FEXWEBKIT_FASTPATH:-/usr/local/lib/libfastpath.so}"
if [ "\${PROOT_FASTPATH:-}" != off ] && [ -r "\$fast_lane" ]; then
  case ":\${LD_PRELOAD:-}:" in
    *":\$fast_lane:"*) ;;
    *) export LD_PRELOAD="\$fast_lane\${LD_PRELOAD:+:\$LD_PRELOAD}" ;;
  esac
fi
exec "$NATIVE/\${0##*/}" "\$@"
HOOK
}

default_gl() {
  case "${VK_DRIVER_FILES:-${VK_ICD_FILENAMES:-}}" in
    */panfrost_icd.*) echo gpu ;;
    *) echo llvmpipe ;;
  esac
}

use_native() {
  mkdir -p "$NATIVE"
  for helper in WebKitWebProcess WebKitNetworkProcess; do
    target="$ROOTFS/usr/lib/$PACKAGE/$helper"
    cmp -s "$SYSTEM/usr/lib/$PACKAGE/$helper" "$NATIVE/$helper" ||
      install -m 755 "$SYSTEM/usr/lib/$PACKAGE/$helper" "$NATIVE/$helper"
    is_hook "$target" || cp -p "$target" "$target.x86"
    hook > "$target.new"
    if cmp -s "$target.new" "$target" && [ -x "$target" ]; then
      rm -f "$target.new"
    else
      chmod 755 "$target.new"
      mv -f "$target.new" "$target"
    fi
  done
}

x86=$(webkit_version "$ROOTFS")
native=$(webkit_version "$SYSTEM")
if [ -z "$x86" ]; then
  echo "fexwebkit: $PACKAGE isn't in the x86_64 system: fexpacman -S $PACKAGE" >&2
  exit 1
fi

unset LD_PRELOAD WEBKIT_NATIVE_GL WEBKIT_DISABLE_COMPOSITING_MODE WEBKIT_DISABLE_DMABUF_RENDERER GDK_GL
if [ "$x86" = "$native" ]; then
  use_native
  export WEBKIT_NATIVE_GL="${FEXWEBKIT_GL:-$(default_gl)}" WEBKIT_DMABUF_RENDERER_FORCE_SHM=1
  export WEBKIT_NATIVE_EGL_VENDOR="${__EGL_VENDOR_LIBRARY_FILENAMES:-}" WEBKIT_NATIVE_GL_DRIVERS="${LIBGL_DRIVERS_PATH:-}"
else
  echo "fexwebkit: slower without the same $PACKAGE on both sides: x86_64 has $x86, this system has ${native:-none} (pacman -S $PACKAGE)" >&2
  export WEBKIT_DISABLE_COMPOSITING_MODE=1 WEBKIT_DISABLE_DMABUF_RENDERER=1 GDK_GL=disable
fi
unset __EGL_VENDOR_LIBRARY_FILENAMES MESA_LOADER_DRIVER_OVERRIDE LIBGL_DRIVERS_PATH
export GALLIUM_DRIVER=llvmpipe
if [ -z "${FEX_THUNKCONFIG:-}" ]; then
  export FEX_THUNKCONFIG="$FEX_HOME/webkit-thunks.json"
  want='{"ThunksDB":{"Vulkan":1,"WaylandClient":0}}'
  [ "$(cat "$FEX_THUNKCONFIG" 2>/dev/null || true)" = "$want" ] || printf '%s\n' "$want" > "$FEX_THUNKCONFIG"
fi
export FEX_VECTORTSOENABLED="${FEX_VECTORTSOENABLED:-0}"
export FEX_MEMCPYSETTSOENABLED="${FEX_MEMCPYSETTSOENABLED:-0}"
export FEX_HALFBARRIERTSOENABLED="${FEX_HALFBARRIERTSOENABLED:-1}"

case "$1" in
  */*) program=$1 ;;
  *) program=/usr/bin/$1 ;;
esac
shift
exec FEX "$program" "$@"
