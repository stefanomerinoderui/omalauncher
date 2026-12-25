#!/bin/sh
set -eu
SRC="${LSOF_SHIM_SRC:-/usr/local/share/omalauncher/lsof-shim.c}"
BIN="${LSOF_SHIM_BIN:-/usr/local/lib/omalauncher/lsof}"
REAL="${LSOF_REAL:-/usr/bin/lsof}"

if [ -f "$SRC" ] && { [ ! -x "$BIN" ] || [ "$SRC" -nt "$BIN" ]; }; then
  for cc in cc clang gcc; do
    if command -v "$cc" >/dev/null 2>&1; then
      mkdir -p "$(dirname "$BIN")"
      tmp="$BIN.$$"
      if "$cc" -O2 "$SRC" -o "$tmp" 2>/dev/null; then
        chmod 755 "$tmp"
        mv -f "$tmp" "$BIN"
      else
        rm -f "$tmp"
      fi
      break
    fi
  done
fi

if [ "${LSOF_BUILD_ONLY:-0}" = 1 ]; then
  [ -x "$BIN" ]
  exit
fi

[ ! -x "$BIN" ] || exec "$BIN" "$@"
[ ! -x "$REAL" ] || exec "$REAL" "$@"
echo "lsof: needs clang, gcc or lsof installed" >&2
exit 127
