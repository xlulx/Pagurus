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
