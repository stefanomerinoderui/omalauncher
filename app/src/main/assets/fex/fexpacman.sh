#!/bin/sh
set -eu
FEX_HOME="$HOME/.fex-emu"
FEXLINKS="${FEXLINKS:-/usr/local/share/omalauncher/fex/fexlinks.sh}"
rootfs=$(sed -n 's/.*"RootFS"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' "$FEX_HOME/Config.json" 2>/dev/null | head -n 1)
ROOTFS="$FEX_HOME/RootFS/${rootfs:-Arch}"
mkdir -p "$ROOTFS/var/lib/pacman" "$FEX_HOME/pkgcache" "$FEX_HOME/nohooks"
db="${FEXPACMAN_DB:-$ROOTFS/var/lib/pacman}"
[ -z "${FEXPACMAN_DB:-}" ] || ln -sfn "$ROOTFS/var/lib/pacman/local" "$db/local"

fex_pacman() {
  pacman --config "$FEX_HOME/pacman-fex.conf" --root "$ROOTFS" --dbpath "$db" \
    --gpgdir "$FEX_HOME/pacman-gpg" --cachedir "$FEX_HOME/pkgcache" --logfile "$FEX_HOME/fexpacman.log" \
    --hookdir "$FEX_HOME/nohooks" "$@"
}

links=yes
case "${1:-}" in
  -Ss*|-Si*|-Sl*|-Sg*|-Sc*) links=no ;;
  -Sy|-Syy) [ $# -gt 1 ] || links=no ;;
  -S*|-R*|-U*|--sync|--remove|--upgrade) ;;
  *) fex_pacman "$@"; exit ;;
esac
[ -z "${FEXPACMAN_DB:-}" ] || links=no
fex_pacman --noscriptlet "$@" || exit
if [ "$links" = yes ] && [ -f "$FEXLINKS" ]; then
  sh "$FEXLINKS" || echo "fexpacman: couldn't link the x86 programs by name" >&2
fi
