#!/bin/sh
set -eu
if [ "${1:-}" != "-S" ] || [ $# -lt 2 ]; then
  echo "usage: fexyay -S <aur-package>..." >&2
  echo "Installs prebuilt (-bin) AUR packages into the FEX RootFS. Packages that compile from source aren't supported." >&2
  exit 2
fi
shift
yay --version >/dev/null
as_builder() {
  su -s /bin/sh -c "export PATH=/usr/local/lib/aur/bin:\$PATH; $1" builder
}
work=$(as_builder 'mktemp -d')
trap 'rm -rf "$work"' EXIT
sed -e 's/^CARCH=.*/CARCH="x86_64"/' -e 's/^CHOST=.*/CHOST="x86_64-pc-linux-gnu"/' /etc/makepkg.conf > "$work/makepkg.conf"
chmod 644 "$work/makepkg.conf"
for pkg in "$@"; do
  as_builder "cd '$work' && /usr/bin/yay -G '$pkg'"
  dir="$work/$pkg"
  [ -f "$dir/PKGBUILD" ] || { echo "fexyay: $pkg not found in the AUR" >&2; exit 1; }
  deps=$(as_builder "cd '$dir' && makepkg --printsrcinfo" | sed -n 's/^\tdepends\(_x86_64\)\{0,1\} = \([^<>=]*\).*/\2/p')
  # shellcheck disable=SC2086
  [ -z "$deps" ] || fexpacman -S --needed --asdeps --noconfirm $deps
  as_builder "cd '$dir' && makepkg --config '$work/makepkg.conf' --nodeps --skippgpcheck --noconfirm"
  fexpacman -U --noconfirm "$dir"/*.pkg.tar.*
done
