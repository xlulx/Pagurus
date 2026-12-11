# Benchmarks

[`guest/bin/pagurus-bench`](../bin/pagurus-bench) runs inside the Linux environment (the app installs it
as `/usr/local/bin/pagurus-bench`) and measures, in milliseconds:

| Key | What |
|---|---|
| `spawn_true_x200` | 200 runs of `/usr/bin/true`: process start cost |
| `spawn_true_par4_x200` | the same 200 runs from 4 shells at once |
| `spawn_true_any_cpu_x200` | the same 200 runs from a shell that set its own CPU set, which proot leaves alone (it keeps a lone shell on its own CPU otherwise); needs `taskset` |
| `spawn_true_no_patch_x200` | with the fast path: the same, without patching the program's system calls (`PROOT_FP_PATCH_SVC=0`) |
| `spawn_true_fp_off_x200` | with the fast path: the same, with its library loaded but off (`PROOT_FP_OFF=1`) |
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
the network. A test whose tool is missing is skipped. `--setup` installs the
tools first: missing Debian packages (ripgrep, npm, python3-venv, a JDK) with
apt, and Gradle into `~/.cache/pagurus-bench`, as Debian's is too old for its
JDK. Run it once:

```bash
pagurus-bench --setup --net ~/linux
```

Each test runs three times (`--repeat N` changes it); the JSON has the
median in `results_ms` and every run in `runs_ms`. It prints JSON with the device, Android version, app and rootfs versions and
the backend, and saves it to `~/pagurus-bench-DATE.json`. Results we keep go
in `results/`, named `DEVICE-BACKEND-DATE.json`.

## Self-test

[`guest/bin/pagurus-selftest`](../bin/pagurus-selftest) (installed as `/usr/local/bin/pagurus-selftest`)
checks that what the environment emulates works, and prints PASS or FAIL per
check. Every run first checks the umask (022, as on Debian) and the fake root
(files look like root's, `chown` succeeds), then:

| Section | What |
|---|---|
| `links` | hard links, which proot's `--link2symlink` turns into symlinks to hidden `.l2s` files: link counts, writes, removal, rename, `cp -l`, `chmod`, and unlinking one name while `chmod` runs on the other, as npm's cache does (needs python3) |
| `dpkg` | building a package with `dpkg-deb`, then installing, upgrading, downgrading and purging it |
| `git` | commits, a local clone (which hard-links objects), `gc --aggressive`, `fsck` |
| `fastpath` | in use: the library is preloaded and answers calls itself, and a later process reuses the libc scan an earlier one left in `/tmp` (no temporary files left there); otherwise why the app's check of it failed (`/var/lib/pagurus/fast-path-check`), or SKIP when it is off |
| `apt` | `apt-get update` and reinstalling `less` (needs the network) |

```bash
pagurus-selftest              # links, dpkg, git and fastpath
pagurus-selftest apt          # one section
```

It exits with 1 if a check failed. Its output is useful in a bug report.

Both tools print the backend (`PAGURUS_BACKEND`: `proot-fastpath` or
`proot`). To compare the two, run them again with Settings → Fast path off,
in a new terminal.
