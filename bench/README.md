# Benchmarks

`guest/pagurus-bench` runs inside the Linux environment (the app installs it
as `/usr/local/bin/pagurus-bench`) and measures, in milliseconds:

| Key | What |
|---|---|
| `spawn_true_x200` | 200 runs of `/usr/bin/true`: process start cost |
| `git_status`, `git_log_1000` | `git status` and `git log -1000 --stat` in a repository you pass |
| `rg_repo` | `rg -c TODO` over that repository |
| `find_usr_files` | `find /usr -type f \| wc -l` |
| `tar_usr_lib` | `tar -cf /dev/null /usr/lib` |
| `sha256_200mb` | SHA-256 of 200 MB (CPU only, a reference) |
| `npm_ci` | `npm ci --offline` of a small project (express, lodash, typescript) |
| `pip_install` | `pip install --no-index` of requests and rich into a fresh venv |
| `gradle_build` | `gradle --no-daemon --offline clean build` of a one-class Java project |

```bash
pagurus-bench                 # without the git and rg tests
git clone --depth 1 https://github.com/torvalds/linux ~/linux
pagurus-bench ~/linux
pagurus-bench --net ~/linux   # also npm and pip
```

`--net` downloads the npm and pip packages once into `~/.cache/pagurus-bench`;
the timed step installs from that copy, so it measures the file system, not
the network. A test whose tool is missing is skipped:

```bash
sudo apt install ripgrep npm python3-venv default-jdk-headless
```

Debian's `gradle` is too old for its JDK; unpack a release from
[gradle.org](https://gradle.org/releases/) and put its `bin` on `PATH`.

It prints JSON with the device, Android version, app and rootfs versions and
the backend, and saves it to `~/pagurus-bench-DATE.json`. Results we keep go
in `results/`, named `DEVICE-BACKEND-DATE.json`.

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
