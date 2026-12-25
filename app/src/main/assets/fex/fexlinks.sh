#!/bin/sh
set -eu
HERE=$(cd "$(dirname "$0")" && pwd)
FEX_HOME="$HOME/.fex-emu"
OUT="${FEXLINKS_DIR:-/usr/local/share/omalauncher/x86}"
rootfs=$(sed -n 's/.*"RootFS"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' "$FEX_HOME/Config.json" 2>/dev/null | head -n 1)
LOCAL="$FEX_HOME/RootFS/${rootfs:-Arch}/var/lib/pacman/local"
skip=$(tr '\n' ' ' < "$HERE/rootfs-packages")
new="$OUT.new"
rm -rf "$new"
mkdir -p "$new/bin"
cat > "$new/run" <<'RUN'
#!/bin/sh
exec FEX "/usr/bin/${0##*/}" "$@"
RUN
cat > "$new/run-webkit" <<'RUN'
#!/bin/sh
exec fexwebkit "${0##*/}" "$@"
RUN
cat > "$new/run-steam" <<'RUN'
#!/bin/sh
exec fexsteam "$@"
RUN
chmod 755 "$new/run" "$new/run-webkit" "$new/run-steam"

programs() {
  set -- "$LOCAL"/*/desc
  [ -f "$1" ] || return 0
  awk -v skip="$skip" '
    BEGIN { split(skip, names, " "); for (i in names) base[names[i]] = 1 }
    FNR == 1 { dir = FILENAME; sub(/\/[^\/]*$/, "", dir); key = "" }
    /^%.*%$/ { key = $0; next }
    $0 == "" { key = ""; next }
    key == "%NAME%" { name[dir] = $0 }
    key == "%REASON%" && $0 == "1" { dependency[dir] = 1 }
    key == "%DEPENDS%" && /^webkit2gtk-4\.1([<>=]|$)/ { webkit[dir] = 1 }
    key == "%FILES%" && /^usr\/bin\/[^\/]+$/ { files[dir] = files[dir] " " substr($0, 9) }
    END {
      for (dir in files) {
        if (dir in dependency || name[dir] in base) continue
        runner = name[dir] == "steam" ? "run-steam" : (dir in webkit ? "run-webkit" : "run")
        count = split(files[dir], list, " ")
        for (i = 1; i <= count; i++) print runner, list[i]
      }
    }
  ' "$@" "$LOCAL"/*/files
}

programs | while read -r runner program; do
  ln -sfn "../$runner" "$new/bin/$program"
done
rm -rf "$OUT"
mv "$new" "$OUT"
