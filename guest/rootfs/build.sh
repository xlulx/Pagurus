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

out=${1:?usage: build.sh OUTDIR VERSION}
# A relative path from here, never from CDPATH, nor taken for an option.
[[ $out == /* ]] || out=./$out
version=${2:?usage: build.sh OUTDIR VERSION}
here=$(dirname -- "$0")

# The version also names files and is passed to setup.sh in a hook.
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

# Hooks are shell words: they name only files in here, a path of plain characters.
work=$(mktemp -d /tmp/pagurus-rootfs.XXXXXXXXXX)
mkdir -m 700 "$work/gnupg"
trap 'rm -rf "$work"' EXIT
mkdir -p -- "$out"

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

cp -a -- "$here/overlay" "$work/overlay"
cp -- "$here/setup.sh" "$work/setup.sh"
packages=$(grep -v -E '^\s*(#|$)' -- "$here/packages.txt" | tr '\n' ',' | sed 's/,$//')
name=pagurus-rootfs-$version
tar=$work/$name.tar

mmdebstrap \
  --arch=arm64 \
  --variant=apt \
  --components=main \
  --include="$packages" \
  "${keyring_args[@]}" \
  --customize-hook="sync-in $work/overlay /" \
  --customize-hook="copy-in $work/setup.sh /tmp" \
  --customize-hook="chroot \"\$1\" /bin/sh /tmp/setup.sh '$version'" \
  --customize-hook='rm -f "$1/tmp/setup.sh"' \
  --customize-hook="chroot \"\$1\" dpkg-query -W -f '\${Package} \${Version}\n' > $work/packages.txt" \
  "$suite" "$tar" \
  "deb $mirror $suite main" \
  "deb $mirror $suite-updates main" \
  "deb $security $suite-security main"

mv "$work/packages.txt" "$work/$name.packages.txt"
xz -T0 -9 -c "$tar" > "$work/$name.tar.xz"
rm -f "$tar"
sum=$(sha256sum < "$work/$name.tar.xz")
printf '%s  %s\n' "${sum%% *}" "$name.tar.xz" > "$work/$name.tar.xz.sha256"

# All into the one directory the path leads to now, the checksum last: it marks a whole set.
(
  cd -P -- "$out"
  for file in "$name.packages.txt" "$name.tar.xz" "$name.tar.xz.sha256"; do
    mv -T -- "$work/$file" "$file"
  done
  ls -l
)
