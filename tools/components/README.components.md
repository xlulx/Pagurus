# Pagurus components

Files the [Pagurus](https://github.com/xlulx/Pagurus) app downloads on demand:
the Debian rootfs now, later the desktop pack and GPU drivers. They are built
and published by workflows in the Pagurus repository; nothing here is edited
by hand.

- `catalog.json`: for each component, the current version, download URL,
  size and SHA-256. The app reads it and checks every download against it.
- Releases: one per component version, tagged `NAME-VERSION` (e.g.
  `rootfs-1`), with the file, its `.sha256` and, for the rootfs, the list of
  installed packages.

## Sources and licenses

The rootfs is built from unmodified Debian packages (`guest/rootfs/build.sh` in the
Pagurus repository). Each package keeps its own license, listed in
`/usr/share/doc/PACKAGE/copyright` inside the rootfs. The exact versions are
in the release's `.packages.txt`; their source code is available from Debian,
e.g. at <https://snapshot.debian.org/> or with `apt-get source PACKAGE`.
Pagurus' own files in the rootfs are GPL-3.0-or-later.
