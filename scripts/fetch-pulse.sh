#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
TARGET_ARCH="${TARGET_ARCH:-aarch64}"
case "$TARGET_ARCH" in
  aarch64) ABI=arm64-v8a ;;
  x86_64) ABI=x86_64 ;;
  *) echo "TARGET_ARCH is aarch64, or x86_64 for scripts/vm.sh, not $TARGET_ARCH" >&2; exit 1 ;;
esac
OUT="${OUT:-$ROOT/app/src/main/jniLibs/$ABI}"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
DOWNLOADS="${DOWNLOADS:-$WORK}"

PULSEAUDIO=17.0
SNDFILE=1.2.2
SPEEXDSP=1.2.1
NDK_VERSION=30.0.16248370

MODULES="native-protocol-unix native-protocol-tcp pipe-sink pipe-source suspend-on-idle null-sink null-source
  loopback combine-sink remap-sink remap-source"

fetch() {
  local name=$1 sha=$2 file="$DOWNLOADS/$1.archive" url
  shift 2
  for url; do
    echo "$sha  $file" | shasum -a 256 -c --status 2>/dev/null && break
    echo "fetching $name from $url"
    curl -fsSL "$url" -o "$file" || true
  done
  echo "$sha  $file" | shasum -a 256 -c --status || { echo "$name: no download with the right SHA256" >&2; exit 1; }
  bsdtar xf "$file" -C "$WORK"
}

fetch pulseaudio 053794d6671a3e397d849e478a80b82a63cb9d8ca296bd35b73317bb5ceb87b5 \
  "https://www.freedesktop.org/software/pulseaudio/releases/pulseaudio-$PULSEAUDIO.tar.xz" \
  "https://sources.buildroot.net/pulseaudio/pulseaudio-$PULSEAUDIO.tar.xz"
fetch libsndfile 3799ca9924d3125038880367bf1468e53a1b7e3686a934f098b7e1d286cdb80e \
  "https://github.com/libsndfile/libsndfile/releases/download/$SNDFILE/libsndfile-$SNDFILE.tar.xz"
fetch speexdsp 8c777343e4a6399569c72abc38a95b24db56882c83dbdb6c6424a5f4aeb54d3d \
  "https://downloads.xiph.org/releases/speex/speexdsp-$SPEEXDSP.tar.gz"

SDK="${ANDROID_HOME:-$(sed -n 's/^sdk\.dir=//p' "$ROOT/local.properties" 2>/dev/null)}"
NDK="$SDK/ndk/$NDK_VERSION"
[ -d "$NDK" ] || { echo "no NDK at $NDK; install ndk;$NDK_VERSION with sdkmanager" >&2; exit 1; }
TC="$(echo "$NDK"/toolchains/llvm/prebuilt/*/bin)"
CC="$TC/$TARGET_ARCH-linux-android29-clang"
CFLAGS=(-O2 -fPIC -fstack-protector-strong -ffunction-sections -fdata-sections)
DEPS="$WORK/deps"
SRC="$WORK/pulseaudio-$PULSEAUDIO"
LOG="$WORK/build.log"
mkdir -p "$DEPS/lib/pkgconfig" "$DEPS/include"

quietly() { "$@" >>"$LOG" 2>&1 || { grep -E 'error:|undefined|ERROR' "$LOG" | tail -40 >&2; tail -10 "$LOG" >&2; exit 1; }; }

echo "building speexdsp"
(cd "$WORK/speexdsp-$SPEEXDSP" &&
  quietly env CC="$CC" AR="$TC/llvm-ar" RANLIB="$TC/llvm-ranlib" CFLAGS="${CFLAGS[*]}" \
    ./configure --host="$TARGET_ARCH-linux-android" --prefix="$DEPS" --disable-shared --disable-examples &&
  quietly make -s -j"$(getconf _NPROCESSORS_ONLN)" install)

echo "building libsndfile"
quietly cmake -S "$WORK/libsndfile-$SNDFILE" -B "$WORK/sndfile" -G Ninja \
  -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" -DANDROID_ABI="$ABI" -DANDROID_PLATFORM=android-29 \
  -DCMAKE_BUILD_TYPE=Release -DCMAKE_C_FLAGS="${CFLAGS[*]}" -DCMAKE_INSTALL_PREFIX="$DEPS" \
  -DCMAKE_POLICY_VERSION_MINIMUM=3.5 -DENABLE_EXTERNAL_LIBS=OFF -DENABLE_MPEG=OFF -DBUILD_PROGRAMS=OFF -DBUILD_EXAMPLES=OFF -DBUILD_TESTING=OFF -DBUILD_SHARED_LIBS=OFF
quietly ninja -C "$WORK/sndfile" install

echo "building pulseaudio"
cp "$ROOT/patches/pulseaudio/ltdl.h" "$DEPS/include/"
mkdir "$WORK/no-modules"
echo 'static const struct module_symbol module_symbols[] = {{"", "", 0}};' >"$WORK/no-modules/module-symbols.h"
quietly "$CC" "${CFLAGS[@]}" -I"$WORK/no-modules" -c "$ROOT/patches/pulseaudio/ltdl.c" -o "$WORK/no-modules/ltdl.o"
quietly "$TC/llvm-ar" rcs "$DEPS/lib/libltdl.a" "$WORK/no-modules/ltdl.o"
quietly "$TC/llvm-ar" rcs "$DEPS/lib/libintl.a"
cp "$ROOT/patches/pulseaudio/ltdl-bind-now.c" "$ROOT/patches/pulseaudio/caps.c" "$SRC/src/daemon/"
cat >"$WORK/android.ini" <<EOF
[binaries]
c = '$CC'
cpp = '$CC++'
ar = '$TC/llvm-ar'
strip = '$TC/llvm-strip'
pkg-config = 'pkg-config'
[properties]
pkg_config_libdir = '$DEPS/lib/pkgconfig'
[built-in options]
c_args = ['-I$DEPS/include', $(printf "'%s', " "${CFLAGS[@]}")]
c_link_args = ['-L$DEPS/lib', '-Wl,--undefined-version']
[host_machine]
system = 'android'
cpu_family = '$TARGET_ARCH'
cpu = '$TARGET_ARCH'
endian = 'little'
EOF
quietly meson setup "$WORK/build" "$SRC" --cross-file "$WORK/android.ini" --buildtype=plain --auto-features=disabled \
  -Dspeex=enabled -Ddatabase=simple -Ddoxygen=false -Dman=false -Dtests=false -Dipv6=true
sed -i.orig -e '/ENABLE_NLS/d' -e '/HAVE_EXECINFO_H/d' "$WORK/build/config.h"
TARGETS="src/daemon/pulseaudio src/libpulsecommon-$PULSEAUDIO.so src/pulse/libpulse.so
  src/pulsecore/libpulsecore-$PULSEAUDIO.so src/pulsecore/libprotocol-native.so"
for module in $MODULES; do TARGETS+=" src/modules/module-$module.so"; done
# shellcheck disable=SC2086
quietly ninja -C "$WORK/build" $TARGETS

echo "linking"
OBJECTS="$WORK/objects"
SYMBOLS="$WORK/module-symbols.h"
mkdir -p "$OBJECTS"
: >"$WORK/declared"
: >"$WORK/listed"
for module in $MODULES; do
  prefix="module_${module//-/_}_LTX_"
  object="$OBJECTS/module-$module.o"
  "$CC" -r -nostdlib -o "$object" "$WORK/build/src/modules/module-$module.so.p/"*.o
  symbols=$("$TC/llvm-nm" --defined-only --extern-only --format=just-symbols "$object" | grep "^${prefix}pa__")
  for symbol in $symbols; do
    echo "extern void $symbol(void);" >>"$WORK/declared"
    echo "    {\"module-$module\", \"${symbol#"$prefix"}\", (lt_ptr) $symbol}," >>"$WORK/listed"
  done
done
{ cat "$WORK/declared"; echo "static const struct module_symbol module_symbols[] = {"; cat "$WORK/listed"; echo "};"; } >"$SYMBOLS"
quietly "$TC/llvm-ar" rcs "$DEPS/lib/libpulsecommon.a" "$WORK/build/src/libpulsecommon-$PULSEAUDIO.so.p/"*.o
mapfile -t SIMD < <(find "$WORK/build/src/pulsecore" -name "*simd*.a")
mkdir -p "$OUT"
quietly "$CC" -O2 -fPIE -pie -I"$WORK" -I"$DEPS/include" -Wl,--gc-sections -Wl,-z,relro,-z,now -Wl,-z,max-page-size=16384 -s \
  -o "$OUT/libpulseaudio.so" "$ROOT/patches/pulseaudio/ltdl.c" "$OBJECTS"/*.o \
  "$WORK/build/src/daemon/pulseaudio.p/"*.o \
  "$WORK/build/src/pulse/libpulse.so.p/"*.o "$WORK/build/src/pulsecore/libpulsecore-$PULSEAUDIO.so.p/"*.o \
  "$WORK/build/src/pulsecore/libprotocol-native.so.p/"*.o \
  "${SIMD[@]}" -L"$DEPS/lib" -lpulsecommon -lsndfile -lspeexdsp -lm -ldl -llog
(cd "$ROOT" && { echo scripts/fetch-pulse.sh; find patches/pulseaudio -type f -not -name '.*' | LC_ALL=C sort; } |
  xargs cat | shasum -a 256 | cut -d' ' -f1) >"$OUT/.pulse-source"
ls -l "$OUT/libpulseaudio.so"
