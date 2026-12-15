# Limitations

Pagurus aims to run anything that runs on Linux. Some things need root or
kernel features that Android does not give apps; this page lists them, with a
way around them where there is one.

## Android stops Linux processes (Android 12+)

Android 12 and later kill an app's child processes beyond 32 across all apps,
and under proot every Linux process is one: `apt`, builds and other long tasks
can stop without an error. Pagurus does not change this setting for you; turn
the limit off yourself:

- Android 14 and later: in Developer options, enable "Disable child process
  restrictions".
- Android 12 and 13: run these over adb, from a computer or over wireless
  debugging:

  ```
  adb shell "/system/bin/device_config set_sync_disabled_for_tests persistent"
  adb shell "/system/bin/device_config put activity_manager max_phantom_processes 2147483647"
  adb shell settings put global settings_enable_monitor_phantom_procs false
  ```

  The first command also stops Android from updating any of its remotely
  managed settings, not only this limit, and stays after a restart. To undo
  it: `adb shell "/system/bin/device_config set_sync_disabled_for_tests none"`,
  and restart the device if updates do not resume.

Settings → General → Background shows these steps while the limit is on.

## No containers

Docker, Podman, LXC and Flatpak need namespaces and cgroups, which Android
does not allow apps to create: `unshare` fails and `/sys/fs/cgroup` cannot be
written.

## No mounts, FUSE or kernel modules

`mount`, `/dev/fuse` and `modprobe` do not work, so neither do sshfs, other
FUSE file systems, loop devices or out-of-tree drivers. AppImages run without
FUSE when started with `--appimage-extract-and-run` (or with
`APPIMAGE_EXTRACT_AND_RUN=1` set).

## No systemd

Linux runs without an init system, so `systemctl` cannot start services. Run
the service's program directly instead.

## Speed

Linux system calls go through proot, so starting many short processes is
slower than on a PC. The [fast path](fast-path.md) answers most file calls
without proot.
