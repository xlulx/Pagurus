# rootfs

The Debian arm64 (trixie) userland that Pagurus runs under proot.

| File | What |
|---|---|
| `build.sh` | Builds it with mmdebstrap: `sudo guest/rootfs/build.sh OUTDIR VERSION` |
| `packages.txt` | Packages on top of Debian's `apt` variant |
| `setup.sh` | Runs once inside the new rootfs: locale, apt sources, placeholders, the user |
| `overlay/` | Files copied into the rootfs as they are |

The `Rootfs` workflow (`.github/workflows/rootfs.yml`, started by hand)
builds it and publishes `pagurus-rootfs-VERSION.tar.xz`, its `.sha256` and
the package list as the release `rootfs-VERSION` of the public
`xlulx/Pagurus-Components` repository, then updates the `rootfs` entry of its
`catalog.json` (`tools/components/update-catalog`), which the app reads.

## Choices for running under proot

- **User `pagurus`** (uid 1000, home `/home/pagurus`) is for terminals and the
  agent. It has `sudo` without a password, which keeps `PAGURUS_*` variables;
  root is proot's fake root.
- **apt** fetches as root (`APT::Sandbox::User "root"`): proot cannot really
  switch to the `_apt` user. Recommended packages are not installed by default.
- **Developer tools** come installed: Python 3 with pip and venv,
  `build-essential` (gcc, make), Node.js with npm, and wget.
- **pip** may install system-wide (`/etc/pip.conf`): the environment is a
  personal sandbox, so Debian's "externally managed environment" guard is
  off. A venv per project is still recommended.
- **Locale** is `C.UTF-8`, which needs no generated locale data.
- **DNS and host name**: `/etc/resolv.conf`, `/etc/hostname` and `/etc/hosts`
  are placeholders; the app writes them when it starts the environment.
- `/etc/pagurus-release` records the rootfs version.

## Building locally on x86

```bash
sudo apt-get install mmdebstrap qemu-user-static binfmt-support arch-test
# (on newer Ubuntu: qemu-user-binfmt instead of qemu-user-static binfmt-support)
arch-test arm64        # must print "arm64: ok"
sudo guest/rootfs/build.sh /tmp/rootfs 1
```

How installed apps update to a new version, keeping `/root` and `/home`:
[docs/rootfs-updates.md](../docs/rootfs-updates.md).
