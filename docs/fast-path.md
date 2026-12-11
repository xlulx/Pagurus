# Fast path

proot stops every process at each system call that takes a path, translates
the path and lets the call go on. The stop costs far more than the call: on a
phone a `stat` takes about 25 µs under proot, and about 0.6 µs with the fast
path. Tools that touch many files (git, find, compilers, package managers)
feel it most.

The fast path is DroidDeck's (`tools/proot/fastpath`): a library preloaded in
the guest translates paths itself and makes most file calls (`stat`, `open`,
`readdir`…) directly, from a page of code that proot lets through without a
stop. Our patch (`third_party/droiddeck/patches/0002-…`) makes it agree with how Pagurus
runs proot:

- **Fake root (`-0`).** Files of the app's own uid and gid look like the
  process's fake owner (`PROOT_FP_FAKE_ID`), as proot shows them: root's, or a
  user's after `runuser` or `su`. The library asks proot for the process's fake
  ids once, and again after the process changes them.
- **`--link2symlink`.** Any call that meets a hidden `.l2s.*` file, or a
  symlink to one, goes to proot, which shows those as hard links
  (`PROOT_FP_L2S`).
- With either, calls that change files (`mkdir`, `unlink`, `rename`, `chown`…)
  go to proot, which emulates them.

Starting a program (`exec`) costs the same either way.

## How the app uses it

`ProotCommand` with `fastPath` set gives proot `PROOT_FASTPATH=KEY` and the
guest the same rootfs, binds and key (`PROOT_FP_*`). The library takes over
only when the process that traces it has that key, so a proot started in the
guest, or plain proot, is not affected.

The library is built from `third_party/droiddeck` with our patches for
Debian's arm64 glibc (`:runtime:buildFastPath`) and packaged as an asset. The
app installs it as `/usr/local/lib/libpagurus-fastpath.so` and lists it in
`/etc/ld.so.preload`, so that programs started with a clean environment load
it too; it removes only its own line there.

## The check

Before using it, the app checks it once per app version, library and rootfs
(`LinuxEnvironment.checkFastPath`): `stat` runs under the fast path with the
library in `LD_PRELOAD` only, and must exit 0, show `/` and `/etc/passwd` as
root's, and report calls the library answered itself. The result is kept in
`files/linux/fastpath.properties`.

Until the check has run, new processes use plain proot and the check runs in
the background. Where it fails, the app keeps plain proot and Settings says
so. Settings → Fast path turns it off; turning it on again checks again.

The check's command, output and result are in
`/var/lib/pagurus/fast-path-check` in the guest. With `PROOT_FP_STATS`, the
library prints why it stayed off (for example `off: not traced`), so the
output says why a check failed; `pagurus-selftest fastpath` shows it.

In the guest, `PAGURUS_BACKEND` is `proot-fastpath` or `proot`, and
`PAGURUS_FASTPATH` is `on`, `off`, `checking` or `failed`.
`pagurus-selftest` and `pagurus-bench` print the backend.
