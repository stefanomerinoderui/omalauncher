#!/bin/sh
set -eu

PROTON_VERSION="${FEXPROTON_VERSION:-GE-Proton11-14}"
PROTON_URL="${FEXPROTON_URL:-https://github.com/GloriousEggroll/proton-ge-custom/releases/download/$PROTON_VERSION/$PROTON_VERSION-x86_64.tar.gz}"
PROTON_SHA256="${FEXPROTON_SHA256:-26bcea3324b68dee68bf6b9b005f4425cdb9c29872e126d790df5abfebe332a8}"
FEX_HOME="$HOME/.fex-emu"
PROTON_BASE="${FEXPROTON_DIR:-$HOME/.local/share/omalauncher/proton}"
PREFIXES="${FEXPROTON_PREFIXES:-$PROTON_BASE/prefixes}"
AUTOSTART_DIR="${FEXPROTON_AUTOSTART_DIR:-$HOME/.config/autostart}"
EPIC_PARENT_SRC="${FEXPROTON_EPIC_PARENT_SRC:-/usr/local/share/omalauncher/fex/epic-parent.c}"
EPIC_PARENT_EXE="$FEX_HOME/epic-parent/EpicGamesLauncher.exe"
PESHARE_SRC="${FEXPROTON_PESHARE_SRC:-/usr/local/share/omalauncher/fex/peshare.c}"
PESHARE_DIR_BASE="$FEX_HOME/peshare"
PROC="${FEXPROTON_PROC:-/proc}"
TMPDIR_PROTON="${FEXPROTON_TMPDIR:-/tmp}"
DESKTOP_TIMEOUT="${FEXPROTON_DESKTOP_TIMEOUT:-150}"
DESKTOP_CALM_WAIT="${FEXPROTON_DESKTOP_CALM_WAIT:-2}"
WINE_HELPERS="cmd.exe conhost.exe epicgameslauncher.exe explorer.exe lsass.exe plugplay.exe reg.exe rpcss.exe services.exe start.exe steam.exe svchost.exe tabtip.exe wineboot.exe winedevice.exe"
RETRY_COUNT="${FEXPROTON_RETRIES:-3}"
RETRY_WAIT="${FEXPROTON_RETRY_WAIT:-15}"
WAYLAND_FLAG_SECONDS=900
GAME_LAUNCHERS="launcher.exe launcherpatcher.exe playgtav.exe rockstarerrorhandler.exe rockstarservice.exe rockstarsteamhelper.exe socialclubhelper.exe"
WINDOW_CHECK_WAIT="${FEXPROTON_WINDOW_CHECK_WAIT:-5}"
CLOSE_EPIC_ALWAYS="$FEX_HOME/close-epic"
CLOSE_EPIC_DELAY="${FEXPROTON_CLOSE_EPIC_DELAY:-5}"

usage() {
  cat >&2 <<EOF
usage: fexproton <command> [options]

  install [tarball]                        download and set up $PROTON_VERSION (verified by SHA-256)
  run [--prefix P] [--wayland] [--close-epic] <exe> [args...]
                                           run a Windows program in prefix P on Xwayland (:0) or Wayland
  desktop [--prefix P] [--wayland] [--autostart [on|off]]
                                           start and keep the prefix's Wine desktop (or toggle autostart)
  clean [--prefix P] [--wait-for PAT] [-- <cmd...>]
                                           end stale Proton processes and locks, then optionally run and retry <cmd>
  rockstar [--prefix P]                    set ServicesPipeTimeout (REG_SZ 180000) and build EpicGamesLauncher.exe
  close-epic [on|off]                      stop the Epic Games launcher and its WebKit helpers to free memory;
                                           on does it for every game once its window is open, as --close-epic does
                                           for one. Epic then can't sync cloud saves when the game ends
  wrap <proton-dir>                        install the fexproton desktop/parent wrapper on a Proton directory
EOF
  exit "${1:-2}"
}

rootfs_path() {
  name=$(sed -n 's/.*"RootFS"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' "$FEX_HOME/Config.json" 2>/dev/null | head -n 1)
  echo "$FEX_HOME/RootFS/${name:-Arch}"
}

find_proton() {
  if [ -f "$PROTON_BASE/current/proton" ]; then
    readlink -f "$PROTON_BASE/current" 2>/dev/null || echo "$PROTON_BASE/current"
    return 0
  fi
  for dir in "$HOME"/.local/share/com.epicgames.eglv2/compat/runtime/GE-Proton* "$PROTON_BASE"/GE-Proton*; do
    if [ -f "$dir/proton" ]; then
      echo "$dir"
      return 0
    fi
  done
  return 1
}

resolve_prefix() {
  case "$1" in
    /*|./*|../*) echo "$1" ;;
    *) echo "$PREFIXES/$1" ;;
  esac
}

prefix_slug() {
  printf '%s' "$1" | tr -c 'A-Za-z0-9._-' '_'
}

ensure_peshare() {
  [ "${PESHARE:-1}" != 0 ] || return 0
  lib64="$PESHARE_DIR_BASE/lib/libpeshare.so"
  lib32="$PESHARE_DIR_BASE/lib32/libpeshare.so"
  if [ -f "$PESHARE_SRC" ] && command -v clang >/dev/null 2>&1; then
    rootfs=$(rootfs_path)
    if [ -d "$rootfs/usr/lib/gcc/x86_64-pc-linux-gnu" ]; then
      for gcc_dir in "$rootfs"/usr/lib/gcc/x86_64-pc-linux-gnu/*; do :; done
      if [ ! -f "$lib64" ] || [ "$PESHARE_SRC" -nt "$lib64" ]; then
        mkdir -p "$PESHARE_DIR_BASE/lib"
        clang -target x86_64-linux-gnu --sysroot="$rootfs" --gcc-install-dir="$gcc_dir" -fuse-ld=lld -shared -fPIC -O2 \
          -o "$lib64.$$" "$PESHARE_SRC" 2>/dev/null && mv -f "$lib64.$$" "$lib64" || rm -f "$lib64.$$"
      fi
      if [ ! -f "$lib32" ] || [ "$PESHARE_SRC" -nt "$lib32" ]; then
        mkdir -p "$PESHARE_DIR_BASE/lib32"
        clang -target i686-linux-gnu -m32 --sysroot="$rootfs" --gcc-install-dir="$gcc_dir" -fuse-ld=lld -shared -fPIC -O2 \
          -o "$lib32.$$" "$PESHARE_SRC" 2>/dev/null && mv -f "$lib32.$$" "$lib32" || rm -f "$lib32.$$"
      fi
    fi
  fi
  if [ -f "$lib64" ] && [ -f "$lib32" ]; then
    mkdir -p "$PESHARE_DIR_BASE/copies"
    prune_stamp="$PESHARE_DIR_BASE/.pruned"
    if [ ! -f "$prune_stamp" ] || [ -n "$(find "$prune_stamp" -mtime +0 2>/dev/null || true)" ]; then
      touch "$prune_stamp" 2>/dev/null || true
      (find "$PESHARE_DIR_BASE/copies" -maxdepth 1 -type f -mtime +30 -delete 2>/dev/null || true) </dev/null >/dev/null 2>&1 &
    fi
    export PESHARE_DIR="$PESHARE_DIR_BASE/copies"
    export LD_PRELOAD="$PESHARE_DIR_BASE/\$LIB/libpeshare.so${LD_PRELOAD:+:$LD_PRELOAD}"
  fi
}

setup_env() {
  prefix=$1
  wayland=$2
  export STEAM_COMPAT_DATA_PATH="$prefix"
  export STEAM_COMPAT_CLIENT_INSTALL_PATH="${STEAM_COMPAT_CLIENT_INSTALL_PATH:-$PROTON_BASE}"
  export WINEPREFIX="$prefix/pfx"
  mkdir -p "$prefix"
  export DISPLAY="${DISPLAY:-:0}"
  export WINEFSYNC="${WINEFSYNC:-1}"
  export PULSE_LATENCY_MSEC="${PULSE_LATENCY_MSEC:-60}"
  if [ -d "$FEX_HOME/udev-shim" ]; then
    export LD_LIBRARY_PATH="$FEX_HOME/udev-shim${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
  fi
  if [ "$wayland" = 1 ]; then
    export PROTON_ENABLE_WAYLAND=1
    export WAYLAND_DISPLAY="${WAYLAND_DISPLAY:-wayland-0}"
  else
    unset PROTON_ENABLE_WAYLAND
  fi
  if [ -f "$FEX_HOME/wine-env.sh" ]; then
    # shellcheck disable=SC1091
    . "$FEX_HOME/wine-env.sh"
  fi
}

patch_services_pipe_timeout() {
  reg="$1/system.reg"
  [ -f "$reg" ] || return 0
  python3 -I - "$reg" <<'PY'
import pathlib, re, sys
p = pathlib.Path(sys.argv[1])
text = p.read_text(encoding="utf-8", errors="surrogateescape")
header = re.compile(r"^\[System\\\\CurrentControlSet\\\\Control\](?:\s+\d+)?\s*$", re.MULTILINE)
entry = re.compile(r'^"ServicesPipeTimeout"=.*$', re.MULTILINE)
desired = '"ServicesPipeTimeout"="180000"'
m = header.search(text)
if not m:
    out = text.rstrip("\n") + "\n\n[System\\\\CurrentControlSet\\\\Control]\n" + desired + "\n"
else:
    start = m.end()
    nxt = re.search(r"^\[", text[start:], re.MULTILINE)
    end = start + nxt.start() if nxt else len(text)
    body = text[start:end]
    if entry.search(body):
        new_body = entry.sub(desired, body, count=1)
    else:
        new_body = "\n" + desired + ("\n" if not body.startswith("\n") else "") + body
    out = text[:start] + new_body + text[end:]
if out != text:
    tmp = p.with_suffix(".reg.tmp")
    tmp.write_text(out, encoding="utf-8", errors="surrogateescape")
    tmp.replace(p)
PY
}

wineserver_runs() {
  [ -x "$1/files/bin/wineserver" ] && "$1/files/bin/wineserver" -k0 2>/dev/null
}

create_prefix() {
  proton_dir=$1
  [ ! -e "$WINEPREFIX/creation_sync_guard" ] || return 0
  ! wineserver_runs "$proton_dir" || return 0
  python3 "$(proton_script "$proton_dir")" getcompatpath / </dev/null >/dev/null 2>&1 || return 1
  [ ! -x "$proton_dir/files/bin/wineserver" ] || "$proton_dir/files/bin/wineserver" -w || true
}

set_services_pipe_timeout() {
  proton_dir=$1
  registry="$WINEPREFIX/system.reg"
  [ -f "$registry" ] || return 0
  ! grep -qx '"ServicesPipeTimeout"="180000"' "$registry" || return 0
  if wineserver_runs "$proton_dir"; then
    python3 "$(proton_script "$proton_dir")" runinprefix reg.exe add 'HKLM\System\CurrentControlSet\Control' \
      /v ServicesPipeTimeout /t REG_SZ /d 180000 /f </dev/null >/dev/null 2>&1 || echo "fexproton: couldn't set ServicesPipeTimeout" >&2
  else
    patch_services_pipe_timeout "$WINEPREFIX"
  fi
}

build_epic_parent() {
  [ -f "$EPIC_PARENT_SRC" ] || { echo "fexproton: missing $EPIC_PARENT_SRC" >&2; return 1; }
  mkdir -p "$(dirname "$EPIC_PARENT_EXE")"
  tmp="$EPIC_PARENT_EXE.$$"
  rootfs=$(rootfs_path)
  if command -v x86_64-w64-mingw32-gcc >/dev/null 2>&1; then
    x86_64-w64-mingw32-gcc -O2 -municode -mwindows "$EPIC_PARENT_SRC" -o "$tmp"
  elif [ -x "$rootfs/usr/bin/x86_64-w64-mingw32-gcc" ] && command -v FEX >/dev/null 2>&1; then
    FEX /usr/bin/x86_64-w64-mingw32-gcc -O2 -municode -mwindows "$EPIC_PARENT_SRC" -o "$tmp"
  else
    echo "fexproton: mingw-w64-gcc isn't installed (fexpacman -S mingw-w64-gcc)" >&2
    return 1
  fi
  mv -f "$tmp" "$EPIC_PARENT_EXE"
}

proton_script() {
  if [ -f "$1/proton.real" ]; then
    echo "$1/proton.real"
  else
    echo "$1/proton"
  fi
}

wrap_proton() {
  dir=$1
  [ -f "$dir/proton" ] || { echo "fexproton: no $dir/proton" >&2; exit 1; }
  if ! grep -q 'fexproton _proton-hook' "$dir/proton"; then
    if head -n 1 "$dir/proton" | grep -q '^#!.*sh$'; then
      [ -f "$dir/proton.real" ] || { echo "fexproton: $dir/proton is a script of its own, without a proton.real" >&2; exit 1; }
      cp -p --backup=numbered "$dir/proton" "$dir/proton.before-fexproton"
      echo "fexproton: kept your own script as $dir/proton.before-fexproton" >&2
    else
      mv -f "$dir/proton" "$dir/proton.real"
    fi
  fi
  cat > "$dir/proton" <<'WRAP'
#!/bin/sh
D=$(cd "$(dirname "$0")" && pwd)
exec fexproton _proton-hook "$D" "$@"
WRAP
  chmod 755 "$dir/proton"
}

proc_scan() {
  WINE_HELPERS="$WINE_HELPERS" GAME_LAUNCHERS="$GAME_LAUNCHERS" python3 -I - "$PROC" "$$" "$@" <<'PY'
import os, re, sys

proc, self_pid, mode = sys.argv[1:4]
extra = sys.argv[4:]
helpers = set(os.environ["WINE_HELPERS"].split())
launchers = set(os.environ["GAME_LAUNCHERS"].split())
skip_verbs = {"run", "runinprefix", "waitforexitandrun", "prewarm", "_proton-hook"}
skip_pids = {self_pid, str(os.getpid())}

def read_bytes(path):
    try:
        with open(path, "rb") as f:
            return f.read()
    except OSError:
        return b""

def pids():
    try:
        entries = os.listdir(proc)
    except OSError:
        return []
    return [name for name in entries if name.isdigit()]

def cmd_parts(pid):
    raw = read_bytes(os.path.join(proc, pid, "cmdline"))
    if not raw:
        return []
    return [p.decode("utf-8", "surrogateescape") for p in raw.split(b"\0") if p]

def prefix_of(pid):
    raw = read_bytes(os.path.join(proc, pid, "environ"))
    for entry in raw.split(b"\0"):
        if entry.startswith(b"STEAM_COMPAT_DATA_PATH="):
            return entry[23:].decode("utf-8", "surrogateescape")
    return ""

def windows_program(parts):
    prog = ""
    for part in parts:
        if part in skip_verbs:
            return ""
        if not prog and part.lower().endswith(".exe"):
            prog = re.sub(r".*[/\\]", "", part.lower())
    return prog

def prefixes_with_games():
    found = set()
    for pid in pids():
        prog = windows_program(cmd_parts(pid))
        if prog and prog not in helpers:
            pfx = prefix_of(pid)
            if pfx:
                found.add(pfx)
    return found

if mode == "explorer":
    target = extra[0]
    for pid in pids():
        joined = " ".join(cmd_parts(pid))
        if ("system32" in joined and "explorer.exe" in joined) or ("explorer.exe" in joined and "/desktop" in joined):
            if prefix_of(pid) == target:
                print(pid)
                sys.exit(0)
    sys.exit(1)

elif mode == "has_game":
    sys.exit(0 if extra[0] in prefixes_with_games() else 1)

elif mode == "epic_pids":
    for pid in pids():
        if pid in skip_pids:
            continue
        joined = " ".join(cmd_parts(pid))
        if not joined or "proot" in joined or "EpicGamesLauncher.exe" in joined:
            continue
        if "epic-games-launcher" in joined or "EpicGamesLauncher" in joined or "native/webkit/WebKit" in joined:
            print(pid)

elif mode == "stale_proton":
    filt = extra[0]
    active = prefixes_with_games()
    for pid in pids():
        if pid in skip_pids:
            continue
        joined = " ".join(cmd_parts(pid))
        if not joined or "proot" in joined:
            continue
        if "proton" in joined and "waitforexitandrun" in joined:
            waits_for = prefix_of(pid)
            if filt and waits_for != filt:
                continue
            if waits_for not in active:
                print(pid)

elif mode == "match":
    pat = re.compile(extra[0])
    for pid in pids():
        if pid in skip_pids:
            continue
        joined = " ".join(cmd_parts(pid))
        if not joined or "fexproton" in joined:
            continue
        if pat.search(joined):
            sys.exit(0)
    sys.exit(1)

elif mode == "game_window":
    target = extra[0]
    ignored = helpers | launchers
    for pid in extra[1:]:
        prog = windows_program(cmd_parts(pid))
        if prog and prog not in ignored and prefix_of(pid) == target:
            sys.exit(0)
    sys.exit(1)
PY
}

explorer_pid() {
  proc_scan explorer "$1"
}

prefix_has_game() {
  proc_scan has_game "$1"
}

cpu_ticks() {
  awk '{print $14+$15}' "$PROC/$1/stat" 2>/dev/null || echo 0
}

wait_desktop_ready() {
  pid=$1
  target_prefix=$2
  log=$3
  t=0
  calm=0
  last=$(cpu_ticks "$pid")
  while [ "$t" -lt 60 ]; do
    sleep "$DESKTOP_CALM_WAIT"
    t=$((t + DESKTOP_CALM_WAIT))
    now=$(cpu_ticks "$pid")
    if [ ! -d "$PROC/$pid" ]; then
      pid=$(explorer_pid "$target_prefix") || return 1
      calm=0
      last=$(cpu_ticks "$pid")
      continue
    fi
    if [ $((now - last)) -le 10 ] && [ "$t" -ge $((DESKTOP_CALM_WAIT * 2)) ]; then
      calm=$((calm + 1))
    else
      calm=0
    fi
    last=$now
    [ "$calm" -ge 2 ] && break
  done
  echo "[$(date +%T)] desktop ready ${t}s after its process appeared" >> "$log"
}

ensure_desktop() {
  proton_dir=$1
  mode_verb=$2
  prefix="$STEAM_COMPAT_DATA_PATH"
  slug=$(prefix_slug "$(basename "$prefix")")
  log="$TMPDIR_PROTON/proton-wrapper-$slug.log"
  lock="$TMPDIR_PROTON/.proton-desktop-$slug.lock"
  modefile="$TMPDIR_PROTON/proton-mode-$slug"
  if [ "${PROTON_ENABLE_WAYLAND:-0}" = 1 ]; then
    mode=wayland
  else
    mode=x11
  fi
  i=0
  while ! mkdir "$lock" 2>/dev/null; do
    owner=$(cat "$lock/pid" 2>/dev/null || true)
    if { [ -n "$owner" ] && ! kill -0 "$owner" 2>/dev/null; } || [ "$i" -ge 180 ]; then
      rm -rf "$lock"
      i=0
      continue
    fi
    sleep 1
    i=$((i + 1))
  done
  echo $$ > "$lock/pid"
  trap 'rm -rf "$lock"' EXIT

  current_mode=$(cat "$modefile" 2>/dev/null || true)
  if [ "$mode_verb" = prewarm ] && [ "${current_mode:-$mode}" != "$mode" ] && prefix_has_game "$prefix"; then
    echo "[$(date +%T)] prewarm: a game runs on the other display; leaving it alone" >> "$log"
    rm -rf "$lock"
    trap - EXIT
    return 0
  fi
  if explorer_pid "$prefix" >/dev/null && [ "$current_mode" != "$mode" ]; then
    if [ -x "$proton_dir/files/bin/wineserver" ]; then
      WINEPREFIX="$prefix/pfx" "$proton_dir/files/bin/wineserver" -k >> "$log" 2>&1 || true
    fi
    j=0
    while explorer_pid "$prefix" >/dev/null && [ "$j" -lt 30 ]; do
      sleep 1
      j=$((j + 1))
    done
  fi
  create_prefix "$proton_dir" || echo "[$(date +%T)] Proton couldn't create $WINEPREFIX" >> "$log"
  set_services_pipe_timeout "$proton_dir"
  echo "$mode" > "$modefile"
  if ! explorer_pid "$prefix" >/dev/null; then
    setsid python3 "$(proton_script "$proton_dir")" runinprefix explorer.exe /desktop </dev/null >> "$log" 2>&1 &
    j=0
    while ! explorer_pid "$prefix" >/dev/null && [ "$j" -lt "$DESKTOP_TIMEOUT" ]; do
      sleep 1
      j=$((j + 1))
    done
    if e=$(explorer_pid "$prefix"); then
      keep="$TMPDIR_PROTON/.proton-keep-$slug.$$"
      rm -f "$keep"
      mkfifo "$keep"
      setsid sh -c 'exec 3<>"$1"; rm -f "$1"; shift; exec "$@" <&3 3<&-' sh "$keep" \
        python3 "$(proton_script "$proton_dir")" runinprefix cmd.exe /c "set /p keep=" </dev/null >> "$log" 2>&1 &
      wait_desktop_ready "$e" "$prefix" "$log" || true
    fi
  fi
  rm -rf "$lock"
  trap - EXIT
}

list_epic_pids() {
  proc_scan epic_pids
}

close_epic() {
  for sig in TERM KILL; do
    pids=$(list_epic_pids)
    [ -n "$pids" ] || return 0
    # shellcheck disable=SC2086
    kill -"$sig" $pids 2>/dev/null || true
    i=0
    while [ "$i" -lt 5 ]; do
      [ -n "$(list_epic_pids)" ] || return 0
      sleep 1
      i=$((i + 1))
    done
  done
}

game_window_open() {
  win_pids=$(omalauncher windows 2>/dev/null | grep -o '"pid": *[0-9]*' | tr -dc '0-9\n')
  [ -n "$win_pids" ] || return 1
  # shellcheck disable=SC2086
  proc_scan game_window "$1" $win_pids
}

close_epic_wanted() {
  [ "${FEXPROTON_CLOSE_EPIC:-0}" = 1 ] || [ -e "$CLOSE_EPIC_ALWAYS" ]
}

schedule_close_epic() {
  (
    while kill -0 "$$" 2>/dev/null; do
      if game_window_open "$1"; then
        sleep "$CLOSE_EPIC_DELAY"
        close_epic
        break
      fi
      sleep "$WINDOW_CHECK_WAIT"
    done
  ) </dev/null >/dev/null 2>&1 &
}

take_wayland_flag() {
  flag="$TMPDIR_PROTON/proton-wayland-next"
  [ -f "$flag" ] || return 1
  age=$(($(date +%s) - $(stat -c %Y "$flag")))
  rm -f "$flag"
  [ "$age" -lt "$WAYLAND_FLAG_SECONDS" ]
}

proton_hook() {
  proton_dir=$1
  shift
  verb=${1:-}
  [ -n "$verb" ] || exit 2
  prefix="${STEAM_COMPAT_DATA_PATH:-$PREFIXES/default}"
  export STEAM_COMPAT_DATA_PATH="$prefix"
  export WINEPREFIX="${WINEPREFIX:-$prefix/pfx}"
  slug=$(prefix_slug "$(basename "$prefix")")
  log="$TMPDIR_PROTON/proton-wrapper-$slug.log"

  if [ "$verb" = waitforexitandrun ]; then
    shift
    set -- run "$@"
    verb=run
  fi

  case "$*" in
    *rocketleague/Binaries/Win64/Launcher.exe*)
      case " $* " in
        *" -noeac "*) ;;
        *) set -- "$@" -noeac ;;
      esac
      ;;
  esac

  if [ "$verb" = run ] && take_wayland_flag; then
    export PROTON_ENABLE_WAYLAND=1
  fi
  if [ "${PROTON_ENABLE_WAYLAND:-0}" = 1 ]; then
    export WAYLAND_DISPLAY="${WAYLAND_DISPLAY:-wayland-0}"
  fi

  if [ "$verb" = prewarm ]; then
    ensure_desktop "$proton_dir" prewarm
    exit 0
  fi

  if [ "$verb" = run ]; then
    ensure_desktop "$proton_dir" run
    case "${2:-}" in
      */PlayGTAV.exe)
        if [ -f "$EPIC_PARENT_EXE" ]; then
          exe="Z:$(printf '%s' "$2" | tr / '\\')"
          shift 2
          set -- run "$EPIC_PARENT_EXE" "$exe" "$@"
        fi
        ;;
    esac
    if close_epic_wanted; then
      schedule_close_epic "$prefix"
    fi
    case ":${LD_PRELOAD:-}:" in
      */libpeshare.so:*) ;;
      *) ensure_peshare ;;
    esac
  fi

  python3 "$(proton_script "$proton_dir")" "$@" >> "$log" 2>&1
}

cmd_install() {
  mkdir -p "$PROTON_BASE"
  tarball=${1:-}
  cleanup=0
  if [ -z "$tarball" ]; then
    tarball="$PROTON_BASE/$PROTON_VERSION-x86_64.tar.gz.part"
    cleanup=1
    curl -fL --retry 3 -o "$tarball" "$PROTON_URL"
    if [ -n "$PROTON_SHA256" ]; then
      echo "$PROTON_SHA256  $tarball" | sha256sum -c --status || {
        rm -f "$tarball"
        echo "fexproton: SHA-256 mismatch for $PROTON_VERSION" >&2
        exit 1
      }
    fi
  fi
  stage="$PROTON_BASE/.unpack.$$"
  rm -rf "$stage"
  mkdir -p "$stage"
  tar -xzf "$tarball" -C "$stage"
  [ "$cleanup" = 0 ] || rm -f "$tarball"
  unpacked=
  for candidate in "$stage"/*; do
    if [ -f "$candidate/proton" ]; then
      unpacked=$candidate
      break
    fi
  done
  if [ -z "$unpacked" ]; then
    rm -rf "$stage"
    echo "fexproton: archive has no proton script" >&2
    exit 1
  fi
  name=$(basename "$unpacked")
  dest="$PROTON_BASE/$name"
  rm -rf "$dest"
  mv "$unpacked" "$dest"
  rm -rf "$stage"
  wrap_proton "$dest"
  ln -sfn "$dest" "$PROTON_BASE/current"
  if [ -f "$EPIC_PARENT_SRC" ]; then
    build_epic_parent 2>/dev/null || true
  fi
  echo "$dest"
}

cmd_run() {
  prefix_arg=default
  wayland=0
  close_epic_flag=0
  while [ $# -gt 0 ]; do
    case "$1" in
      --prefix) prefix_arg=$2; shift 2 ;;
      --wayland) wayland=1; shift ;;
      --close-epic) close_epic_flag=1; shift ;;
      --) shift; break ;;
      -*) echo "fexproton run: unknown option $1" >&2; exit 2 ;;
      *) break ;;
    esac
  done
  [ $# -ge 1 ] || usage 2
  proton_dir=$(find_proton) || { echo "fexproton: Proton isn't installed: fexproton install" >&2; exit 1; }
  prefix=$(resolve_prefix "$prefix_arg")
  setup_env "$prefix" "$wayland"
  if [ "$close_epic_flag" = 1 ]; then
    export FEXPROTON_CLOSE_EPIC=1
  fi
  if [ -f "$1" ]; then
    exe=$(readlink -f "$1" 2>/dev/null || echo "$1")
    shift
    cd "$(dirname "$exe")"
    set -- "$exe" "$@"
  fi
  proton_hook "$proton_dir" run "$@"
}

cmd_desktop() {
  prefix_arg=default
  wayland=0
  autostart=
  while [ $# -gt 0 ]; do
    case "$1" in
      --prefix) prefix_arg=$2; shift 2 ;;
      --wayland) wayland=1; shift ;;
      --autostart)
        if [ "${2:-}" = on ] || [ "${2:-}" = off ]; then
          autostart=$2
          shift 2
        else
          autostart=on
          shift
        fi
        ;;
      *) echo "fexproton desktop: unknown option $1" >&2; exit 2 ;;
    esac
  done
  slug=$(prefix_slug "$prefix_arg")
  entry="$AUTOSTART_DIR/fexproton-desktop-$slug.desktop"
  if [ "$autostart" = off ]; then
    rm -f "$entry"
    return 0
  fi
  if [ "$autostart" = on ]; then
    mkdir -p "$AUTOSTART_DIR"
    flag=""
    [ "$wayland" = 1 ] && flag=" --wayland"
    cat > "$entry" <<DESKTOP
[Desktop Entry]
Type=Application
Name=Proton desktop ($prefix_arg)
Exec=fexproton desktop --prefix $prefix_arg$flag
Hidden=false
DESKTOP
    return 0
  fi
  proton_dir=$(find_proton) || { echo "fexproton: Proton isn't installed: fexproton install" >&2; exit 1; }
  prefix=$(resolve_prefix "$prefix_arg")
  setup_env "$prefix" "$wayland"
  proton_hook "$proton_dir" prewarm
}

clean_stale_locks() {
  for lock in "$TMPDIR_PROTON"/.proton-desktop-*.lock; do
    [ -d "$lock" ] || continue
    owner=$(cat "$lock/pid" 2>/dev/null || true)
    if [ -z "$owner" ] || ! kill -0 "$owner" 2>/dev/null; then
      rm -rf "$lock"
    fi
  done
}

stale_proton_pids() {
  proc_scan stale_proton "$1"
}

has_matching_process() {
  proc_scan match "$1"
}

cmd_clean() {
  filter_prefix=
  wait_pat=
  while [ $# -gt 0 ]; do
    case "$1" in
      --prefix) filter_prefix=$(resolve_prefix "$2"); shift 2 ;;
      --wait-for) wait_pat=$2; shift 2 ;;
      --) shift; break ;;
      -*) echo "fexproton clean: unknown option $1" >&2; exit 2 ;;
      *) break ;;
    esac
  done
  clean_stale_locks
  for sig in TERM KILL; do
    pids=$(stale_proton_pids "$filter_prefix")
    [ -n "$pids" ] || break
    # shellcheck disable=SC2086
    kill -"$sig" $pids 2>/dev/null || true
    sleep 1
  done
  [ $# -gt 0 ] || return 0
  attempt=0
  while [ "$attempt" -lt "$RETRY_COUNT" ]; do
    attempt=$((attempt + 1))
    "$@" || true
    [ -n "$wait_pat" ] || return 0
    waited=0
    while [ "$waited" -lt "$RETRY_WAIT" ]; do
      if has_matching_process "$wait_pat"; then
        return 0
      fi
      sleep 1
      waited=$((waited + 1))
    done
    clean_stale_locks
  done
  echo "fexproton clean: $wait_pat didn't appear after $RETRY_COUNT attempts" >&2
  return 1
}

cmd_close_epic() {
  case "${1:-}" in
    "") close_epic ;;
    on) mkdir -p "$FEX_HOME" && touch "$CLOSE_EPIC_ALWAYS" ;;
    off) rm -f "$CLOSE_EPIC_ALWAYS" ;;
    *) usage 2 ;;
  esac
}

cmd_rockstar() {
  prefix_arg=default
  while [ $# -gt 0 ]; do
    case "$1" in
      --prefix) prefix_arg=$2; shift 2 ;;
      *) echo "fexproton rockstar: unknown option $1" >&2; exit 2 ;;
    esac
  done
  proton_dir=$(find_proton) || { echo "fexproton: Proton isn't installed: fexproton install" >&2; exit 1; }
  setup_env "$(resolve_prefix "$prefix_arg")" 0
  create_prefix "$proton_dir" || { echo "fexproton: Proton couldn't create $WINEPREFIX" >&2; exit 1; }
  set_services_pipe_timeout "$proton_dir"
  build_epic_parent
}

[ $# -ge 1 ] || usage 2
cmd=$1
shift
case "$cmd" in
  -h|--help|help) usage 0 ;;
  install) cmd_install "$@" ;;
  run) cmd_run "$@" ;;
  desktop) cmd_desktop "$@" ;;
  clean) cmd_clean "$@" ;;
  rockstar) cmd_rockstar "$@" ;;
  close-epic) cmd_close_epic "$@" ;;
  wrap) [ $# -eq 1 ] || usage 2; wrap_proton "$1" ;;
  _proton-hook) proton_hook "$@" ;;
  *) usage 2 ;;
esac
