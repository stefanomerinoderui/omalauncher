#!/bin/sh
set -eu
FEX_HOME="$HOME/.fex-emu"
rootfs=$(sed -n 's/.*"RootFS"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' "$FEX_HOME/Config.json" 2>/dev/null | head -n 1)
ROOTFS="$FEX_HOME/RootFS/${rootfs:-Arch}"
mkdir -p "$ROOTFS/var/lib/pacman" "$FEX_HOME/pkgcache" "$FEX_HOME/nohooks"
exec pacman --config "$FEX_HOME/pacman-fex.conf" --root "$ROOTFS" --dbpath "$ROOTFS/var/lib/pacman" \
  --gpgdir "$FEX_HOME/pacman-gpg" --cachedir "$FEX_HOME/pkgcache" --logfile "$FEX_HOME/fexpacman.log" \
  --hookdir "$FEX_HOME/nohooks" --noscriptlet "$@"
