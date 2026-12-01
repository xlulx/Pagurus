#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Runs inside the new rootfs (from rootfs/build.sh), as root, once.
#   setup.sh VERSION
set -eu
version=$1

# Locale: C.UTF-8 is built into glibc, so no locale data is generated.
printf 'LANG=C.UTF-8\n' > /etc/default/locale

# apt sources, in deb822 form, as a fresh Debian install has them.
rm -f /etc/apt/sources.list
cat > /etc/apt/sources.list.d/debian.sources <<'EOF'
Types: deb
URIs: https://deb.debian.org/debian
Suites: trixie trixie-updates
Components: main
Signed-By: /usr/share/keyrings/debian-archive-keyring.gpg

Types: deb
URIs: https://security.debian.org/debian-security
Suites: trixie-security
Components: main
Signed-By: /usr/share/keyrings/debian-archive-keyring.gpg
EOF

# The app writes these at every start (DNS and the host name follow the
# device); placeholders until then.
printf 'nameserver 1.1.1.1\nnameserver 8.8.8.8\n' > /etc/resolv.conf
printf 'pagurus\n' > /etc/hostname
printf '127.0.0.1 localhost\n::1 localhost ip6-localhost ip6-loopback\n127.0.1.1 pagurus\n' > /etc/hosts

# What the app reads to know which rootfs it runs.
cat > /etc/pagurus-release <<EOF
PAGURUS_ROOTFS_VERSION=$version
DEBIAN_SUITE=trixie
EOF

chmod 0755 /usr/local/bin/sudo

apt-get clean
rm -rf /var/lib/apt/lists/* /var/cache/apt/*.bin /var/log/apt/* /var/log/dpkg.log \
  /var/log/alternatives.log /var/tmp/* /tmp/*
