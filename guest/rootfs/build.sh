#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Builds the Pagurus Debian arm64 rootfs with mmdebstrap.
#
#   guest/rootfs/build.sh OUTDIR VERSION
#
# Writes to OUTDIR:
#   pagurus-rootfs-VERSION.tar.xz          the rootfs
#   pagurus-rootfs-VERSION.tar.xz.sha256   its SHA-256, as the app checks it
#   pagurus-rootfs-VERSION.packages.txt    installed packages and versions
#
# Needs: mmdebstrap, gpg, xz, and either an arm64 host or qemu-user-static with
# binfmt_misc for arm64 (arch-test arm64 says "ok"). Run as root.
set -euo pipefail

# Hooks below put the version and paths in single-quoted shell words.
plain_path() {
  if [[ $1 == *\'* || $1 == *$'\n'* ]]; then
    echo "Paths may not have quotes or line breaks: $1" >&2
    exit 1
  fi
}
# Before the command substitutions, which drop trailing line breaks.
plain_path "${1:?usage: build.sh OUTDIR VERSION}"
plain_path "$0"
plain_path "$PWD"
out=$(realpath -m "$1")
version=${2:?usage: build.sh OUTDIR VERSION}
here=$(cd "$(dirname "$0")" && pwd)
# And after, for what symlinks resolved to.
plain_path "$out"
plain_path "$here"
if ! [[ $version =~ ^[0-9A-Za-z][0-9A-Za-z.+~_-]*$ ]]; then
  echo "VERSION may only have letters, digits and . + ~ _ - (got: $version)" >&2
  exit 1
fi

suite=trixie
mirror=https://deb.debian.org/debian
security=https://security.debian.org/debian-security

# Debian's archive keyring, pinned, so the build does not depend on how old
# the build host's copy is.
keyring_deb=debian-archive-keyring_2025.1_all.deb
keyring_sha256=9ea7778e443144ca490668737a8ab22dd3e748bb99e805e22ec055abeb3c7fac

if [[ $(uname -m) != aarch64 ]] && ! arch-test arm64 >/dev/null 2>&1; then
  echo "arm64 binaries cannot run here: install qemu-user-static and enable binfmt_misc" >&2
  exit 1
fi

work=$(mktemp -d)
mkdir -m 700 "$work/gnupg"
trap 'rm -rf "$work"' EXIT
mkdir -p "$out"

curl -fsSL --retry 5 --retry-all-errors -o "$work/$keyring_deb" "$mirror/pool/main/d/debian-archive-keyring/$keyring_deb"
echo "$keyring_sha256  $work/$keyring_deb" | sha256sum -c - >/dev/null
dpkg-deb -x "$work/$keyring_deb" "$work/keyring"
# Re-export the keys as a classic keyring: older apt versions (e.g. Ubuntu
# 24.04's) cannot read the format the package ships them in.
gpg --batch --quiet --no-default-keyring --homedir "$work/gnupg" \
  --keyring "$work/keyring/usr/share/keyrings/debian-archive-keyring.pgp" \
  --export > "$work/debian-archive-keyring.gpg"
# apt checks signatures as its _apt user, which must be able to read it.
chmod 0755 "$work"
chmod 0644 "$work/debian-archive-keyring.gpg"
keyring_args=(--keyring="$work/debian-archive-keyring.gpg")

packages=$(grep -v -E '^\s*(#|$)' "$here/packages.txt" | tr '\n' ',' | sed 's/,$//')
name=pagurus-rootfs-$version
tar=$work/$name.tar

mmdebstrap \
  --arch=arm64 \
  --variant=apt \
  --components=main \
  --include="$packages" \
  "${keyring_args[@]}" \
  --customize-hook="sync-in '$here/overlay' /" \
  --customize-hook="copy-in '$here/setup.sh' /tmp" \
  --customize-hook='chroot "$1" /bin/sh /tmp/setup.sh '"'$version'" \
  --customize-hook='rm -f "$1/tmp/setup.sh"' \
  --customize-hook="chroot \"\$1\" dpkg-query -W -f '\${Package} \${Version}\n' > '$out/$name.packages.txt'" \
  "$suite" "$tar" \
  "deb $mirror $suite main" \
  "deb $mirror $suite-updates main" \
  "deb $security $suite-security main"

xz -T0 -9 -c "$tar" > "$out/$name.tar.xz"
(cd "$out" && sha256sum "$name.tar.xz" > "$name.tar.xz.sha256")
ls -l "$out"
