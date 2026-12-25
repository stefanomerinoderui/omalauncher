#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SDK="${ANDROID_HOME:-$HOME/Android/Sdk}"
CACHE="${XDG_CACHE_HOME:-$HOME/.cache}/omalauncher-vm"
AVD=omalauncher
AVD_DIR="$HOME/.android/avd/$AVD.avd"
PORT=5554
IMAGE="system-images;android-36;google_apis;x86_64"
TOOLS_URL="https://dl.google.com/android/repository/commandlinetools-linux-17093898_latest.zip"
TOOLS_SHA256=c71a5ad028f8cd0ed744b0876beb0007f93d082a7ba3e215685bb2b6420da9d3
ARCH_ISO="https://geo.mirror.pkgbuild.com/iso/latest"
ARCH_BOOTSTRAP=archlinux-bootstrap-x86_64.tar.zst
APP_TARBALL=ArchLinuxARM-aarch64-latest.tar.gz
BOOT_SECONDS=240

export ANDROID_HOME="$SDK"
export ANDROID_ADB_SERVER_PORT=5038
export ADB_MDNS_AUTO_CONNECT=0
export ANDROID_SERIAL="emulator-$PORT"
export OMALAUNCHER_PKG=dev.omalauncher.dev
export PATH="$SDK/platform-tools:$PATH"

usage() {
  cat >&2 <<'EOF'
scripts/vm.sh: the launcher's x86_64 debug build in an Android emulator, with Arch Linux x86_64.

  create            install the SDK tools and the system image, create the virtual device
  start [--window]  boot it (no window by default) and wait until it is up
  stop              shut it down
  env               print the variables for scripts/dev.sh: eval "$(scripts/vm.sh env)"
  install           build the x86_64 dev copy and install it (needs fetch-proot.sh, see below)
  rootfs            put an Arch Linux x86_64 archive where the app's setup looks for one
  wheel <notches>   turn a virtual mouse wheel; fractions act like a high-resolution wheel
  pad [seconds]     connect a virtual gamepad with motors, press A each second (10 s by default)

It uses an adb server of its own, which never connects to devices on the network.
The x86_64 libraries come from: TARGET_ARCH=x86_64 scripts/fetch-proot.sh
There is no FEX, fast lane, voice or built-in terminal on x86_64.
EOF
  exit 2
}

fail() {
  echo "$*" >&2
  exit 1
}

fetch() {
  local url="$1" file="$2" sha="$3"
  if [ -f "$file" ] && echo "$sha  $file" | sha256sum -c --status; then
    return
  fi
  echo "downloading $(basename "$file")"
  curl -fL --retry 3 --progress-bar -o "$file.part" "$url"
  echo "$sha  $file.part" | sha256sum -c --status || fail "$file: SHA256 mismatch"
  mv "$file.part" "$file"
}

sdk_tool() {
  local tool="$SDK/cmdline-tools/latest/bin/$1"
  shift
  [ -x "$tool" ] || fail "no $tool; run scripts/vm.sh create"
  "$tool" "$@"
}

install_tools() {
  [ -x "$SDK/cmdline-tools/latest/bin/sdkmanager" ] && return
  local unpacked
  mkdir -p "$CACHE" "$SDK/cmdline-tools"
  fetch "$TOOLS_URL" "$CACHE/cmdline-tools.zip" "$TOOLS_SHA256"
  unpacked="$(mktemp -d "$CACHE/tools.XXXXXX")"
  bsdtar -xf "$CACHE/cmdline-tools.zip" -C "$unpacked"
  mv "$unpacked/cmdline-tools" "$SDK/cmdline-tools/latest"
  rmdir "$unpacked"
}

set_config() {
  local key="$1" value="$2" file="$AVD_DIR/config.ini"
  sed -i "/^$key *=/d" "$file"
  echo "$key=$value" >>"$file"
}

cmd_create() {
  install_tools
  sdk_tool sdkmanager --sdk_root="$SDK" "$IMAGE"
  if [ ! -d "$AVD_DIR" ]; then
    echo no | sdk_tool avdmanager create avd --name "$AVD" --package "$IMAGE" --device medium_phone
  fi
  set_config hw.cpu.ncore 6
  set_config hw.ramSize 6144
  set_config disk.dataPartition.size 16G
  set_config hw.gpu.enabled yes
  set_config hw.gpu.mode host
  set_config hw.keyboard yes
  set_config fastboot.forceColdBoot yes
  echo "created $AVD; start it with scripts/vm.sh start"
}

running() {
  adb -s "$ANDROID_SERIAL" get-state >/dev/null 2>&1
}

need_running() {
  running || fail "the virtual device isn't running; run scripts/vm.sh start"
}

booted() {
  [ "$(adb -s "$ANDROID_SERIAL" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]
}

cmd_start() {
  local window=(-no-window)
  [ "${1:-}" = --window ] && window=()
  [ -d "$AVD_DIR" ] || fail "no virtual device $AVD; run scripts/vm.sh create"
  mkdir -p "$CACHE"
  if ! running; then
    adb start-server >/dev/null 2>&1
    setsid nohup "$SDK/emulator/emulator" -avd "$AVD" -port "$PORT" -no-snapshot -no-boot-anim -gpu host "${window[@]}" \
      >"$CACHE/emulator.log" 2>&1 </dev/null &
  fi
  local waited=0
  until booted; do
    [ $waited -lt $BOOT_SECONDS ] || fail "not up after $BOOT_SECONDS s; see $CACHE/emulator.log"
    sleep 2
    waited=$((waited + 2))
  done
  adb -s "$ANDROID_SERIAL" shell svc power stayon true
  adb -s "$ANDROID_SERIAL" shell input keyevent KEYCODE_WAKEUP
  adb -s "$ANDROID_SERIAL" shell wm dismiss-keyguard
  echo "$ANDROID_SERIAL is up after $waited s"
}

cmd_stop() {
  running || return 0
  adb -s "$ANDROID_SERIAL" emu kill >/dev/null
}

cmd_env() {
  local name
  for name in ANDROID_HOME ANDROID_ADB_SERVER_PORT ADB_MDNS_AUTO_CONNECT ANDROID_SERIAL OMALAUNCHER_PKG PATH; do
    printf 'export %s=%q\n' "$name" "${!name}"
  done
}

cmd_install() {
  need_running
  "$ROOT/gradlew" -q -p "$ROOT" -Pomalauncher.abi=x86_64 -Pomalauncher.devSuffix=.dev :app:assembleFossDebug </dev/null
  adb -s "$ANDROID_SERIAL" install -r "$ROOT/app/build/outputs/apk/foss/debug/app-foss-debug.apk"
}

make_rootfs() {
  local target="$1" bootstrap="$CACHE/$ARCH_BOOTSTRAP" sha work
  sha="$(curl -fsSL --retry 3 "$ARCH_ISO/sha256sums.txt" | awk -v name="$ARCH_BOOTSTRAP" '$2 == name { print $1 }')"
  [ -n "$sha" ] || fail "no checksum for $ARCH_BOOTSTRAP in $ARCH_ISO"
  fetch "$ARCH_ISO/$ARCH_BOOTSTRAP" "$bootstrap" "$sha"
  work="$(mktemp -d "$CACHE/rootfs.XXXXXX")"
  mkdir -p "$work/overlay/etc" "$work/overlay/usr/share/pacman/keyrings"
  bsdtar -xOf "$bootstrap" root.x86_64/etc/pacman.conf |
    sed "s|^Include = /etc/pacman.d/mirrorlist|Server = https://geo.mirror.pkgbuild.com/\$repo/os/\$arch|" >"$work/overlay/etc/pacman.conf"
  local part
  for part in .gpg -trusted -revoked; do
    bsdtar -xOf "$bootstrap" "root.x86_64/usr/share/pacman/keyrings/archlinux$part" \
      >"$work/overlay/usr/share/pacman/keyrings/archlinuxarm$part"
  done
  bsdtar --gid 0 --uid 0 -cf "$work/overlay.tar" -C "$work/overlay" etc usr
  bsdtar -czf "$target.part" -s '|^root\.x86_64/||' --exclude root.x86_64/etc/pacman.conf "@$bootstrap" "@$work/overlay.tar"
  mv "$target.part" "$target"
  rm -r "$work"
}

cmd_rootfs() {
  need_running
  mkdir -p "$CACHE"
  local tarball="$CACHE/$APP_TARBALL" files="/sdcard/Android/data/$OMALAUNCHER_PKG/files"
  [ -f "$tarball" ] || make_rootfs "$tarball"
  adb -s "$ANDROID_SERIAL" root >/dev/null
  adb -s "$ANDROID_SERIAL" wait-for-device
  adb -s "$ANDROID_SERIAL" shell pm path "$OMALAUNCHER_PKG" >/dev/null || fail "$OMALAUNCHER_PKG isn't installed; run scripts/vm.sh install"
  adb -s "$ANDROID_SERIAL" shell mkdir -p "$files"
  adb -s "$ANDROID_SERIAL" push "$tarball" "$files/$APP_TARBALL"
  local owner
  owner="$(adb -s "$ANDROID_SERIAL" shell stat -c %u "/data/data/$OMALAUNCHER_PKG" | tr -d '\r')"
  adb -s "$ANDROID_SERIAL" shell chown -R "$owner" "/data/media/0/Android/data/$OMALAUNCHER_PKG"
}

cmd_wheel() {
  [ $# -eq 1 ] || usage
  need_running
  python3 -I - "$1" <<'PY' | adb -s "$ANDROID_SERIAL" shell uinput -
import json
import sys

UNITS_PER_NOTCH = 120
units = round(float(sys.argv[1]) * UNITS_PER_NOTCH)
events = ["EV_REL", "REL_WHEEL_HI_RES", units]
if abs(units) >= UNITS_PER_NOTCH:
    events += ["EV_REL", "REL_WHEEL", int(units / UNITS_PER_NOTCH)]
device = {
    "id": 1,
    "command": "register",
    "name": "VM mouse",
    "vid": 0x18D1,
    "pid": 0x2C42,
    "bus": "usb",
    "configuration": [
        {"type": "UI_SET_EVBIT", "data": ["EV_KEY", "EV_REL"]},
        {"type": "UI_SET_KEYBIT", "data": ["BTN_LEFT", "BTN_RIGHT", "BTN_MIDDLE"]},
        {"type": "UI_SET_RELBIT", "data": ["REL_X", "REL_Y", "REL_WHEEL", "REL_WHEEL_HI_RES"]},
    ],
}
move = {"id": 1, "command": "inject", "events": ["EV_REL", "REL_X", 1, "EV_SYN", "SYN_REPORT", 0]}
turn = {"id": 1, "command": "inject", "events": events + ["EV_SYN", "SYN_REPORT", 0]}
wait = {"id": 1, "command": "delay", "duration": 1000}
for command in (device, wait, move, wait, turn, wait):
    print(json.dumps(command))
PY
}

cmd_pad() {
  need_running
  python3 -I - "${1:-10}" <<'PY' | adb -s "$ANDROID_SERIAL" shell uinput -
import json
import sys

FF_RUMBLE = 0x50
STICK = {"minimum": -32768, "maximum": 32767, "fuzz": 16, "flat": 128}
TRIGGER = {"minimum": 0, "maximum": 255}
HAT = {"minimum": -1, "maximum": 1}
AXES = {
    "ABS_X": STICK,
    "ABS_Y": STICK,
    "ABS_RX": STICK,
    "ABS_RY": STICK,
    "ABS_Z": TRIGGER,
    "ABS_RZ": TRIGGER,
    "ABS_HAT0X": HAT,
    "ABS_HAT0Y": HAT,
}
BTN_A = 0x130
BUTTONS = [BTN_A, 0x131, 0x133, 0x134, 0x136, 0x137, 0x13A, 0x13B, 0x13C, 0x13D, 0x13E]


def send(command, **fields):
    print(json.dumps({"id": 1, "command": command, **fields}))


def press(value):
    send("inject", events=["EV_KEY", BTN_A, value, "EV_SYN", "SYN_REPORT", 0])
    send("delay", duration=500)


send(
    "register",
    name="VM gamepad",
    vid=0x045E,
    pid=0x028E,
    bus="usb",
    ff_effects_max=16,
    configuration=[
        {"type": "UI_SET_EVBIT", "data": ["EV_KEY", "EV_ABS", "EV_FF"]},
        {"type": "UI_SET_KEYBIT", "data": BUTTONS},
        {"type": "UI_SET_ABSBIT", "data": list(AXES)},
        {"type": "UI_SET_FFBIT", "data": [FF_RUMBLE]},
    ],
    abs_info=[{"code": code, "info": {"value": 0, "resolution": 0, "fuzz": 0, "flat": 0, **limits}} for code, limits in AXES.items()],
)
send("delay", duration=1000)
for _ in range(int(sys.argv[1])):
    press(1)
    press(0)
PY
}

[ $# -ge 1 ] || usage
sub="$1"
shift
case "$sub" in
  create) cmd_create ;;
  start) cmd_start "$@" ;;
  stop) cmd_stop ;;
  env) cmd_env ;;
  install) cmd_install ;;
  rootfs) cmd_rootfs ;;
  wheel) cmd_wheel "$@" ;;
  pad) cmd_pad "$@" ;;
  *) usage ;;
esac
