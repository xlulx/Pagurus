# Benchmarks

`guest/pagurus-bench` runs inside the Linux environment (the app installs it
as `/usr/local/bin/pagurus-bench`) and measures, in milliseconds:

| Key | What |
|---|---|
| `spawn_true_x200` | 200 runs of `/usr/bin/true`: process start cost |
| `git_status`, `git_log_1000` | `git status` and `git log -1000 --stat` in a repository you pass |
| `find_usr_files` | `find /usr -type f \| wc -l` |
| `tar_usr_lib` | `tar -cf /dev/null /usr/lib` |
| `sha256_200mb` | SHA-256 of 200 MB (CPU only, a reference) |

```bash
pagurus-bench                 # without the git tests
git clone --depth 1 https://github.com/torvalds/linux ~/linux
pagurus-bench ~/linux
```

It prints JSON with the device, Android version, app and rootfs versions and
the backend, and saves it to `~/pagurus-bench-DATE.json`. Results we keep go
in `results/`, named `DEVICE-BACKEND-DATE.json`.

More benchmarks (ripgrep, npm, pip, a Gradle build) come with the
performance work.

## Self-test

`guest/pagurus-selftest` (installed as `/usr/local/bin/pagurus-selftest`)
checks that what the environment emulates works, and prints PASS or FAIL per
check. Every run first checks the umask (022, as on Debian) and the fake root
(files look like root's, `chown` succeeds), then:

| Section | What |
|---|---|
| `links` | hard links, which proot's `--link2symlink` turns into symlinks to hidden `.l2s` files: link counts, writes, removal, rename, `cp -l`, `chmod` |
| `dpkg` | building a package with `dpkg-deb`, then installing, upgrading, downgrading and purging it |
| `git` | commits, a local clone (which hard-links objects), `gc --aggressive`, `fsck` |
| `fastpath` | in use: the library is preloaded and answers calls itself; otherwise why the app's check of it failed (`/var/lib/pagurus/fast-path-check`), or SKIP when it is off |
| `apt` | `apt-get update` and reinstalling `less` (needs the network) |

```bash
pagurus-selftest              # links, dpkg, git and fastpath
pagurus-selftest apt          # one section
```

It exits with 1 if a check failed. Its output is useful in a bug report.

Both tools print the backend (`PAGURUS_BACKEND`: `proot-fastpath` or
`proot`). To compare the two, run them again with Settings → Fast path off,
in a new terminal.
