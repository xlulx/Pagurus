# Pagurus

*Working name.* An open-source, fast, real Linux environment for Android,
with a built-in desktop and a coding agent that works with Claude.

> **Status: alpha.** The Linux environment, the terminal and the agent chat
> work, with a fast path for proot; the desktop and device control are still
> to come.
> Expect rough edges, and back up anything important in the Linux environment.

Pagurus is the genus of the hermit crab, which lives in a shell it did not
build: Pagurus runs a Debian userland inside Android, without root.

## What works

- **Debian userland** (trixie, arm64) without root, under a patched proot.
  Installed with one tap: the app downloads it, checks it and unpacks it.
- **Terminal** — tabs, physical keyboard shortcuts, copy and paste. Sessions
  keep running in the background.
- **Coding agent** — the app installs Claude Code inside the Linux
  environment, signs it in with your Claude account (Pro or Max) and gives it
  a chat screen: streaming replies, tool calls as cards with their output or
  diff, and a permission card before every change or command by default.
  Model and permission mode (ask first, accept edits, plan only, auto) are in
  Settings.
- On tablets, chat and terminal side by side; on phones, as tabs.

## Planned

- **Speed** — a fast path for proot, and an experimental native mode.
- **Agent** — session list, attachments, environment information for the
  agent, and, with a separate switch (off by default), managing the device
  itself over wireless adb.
- **Built-in Wayland desktop** — LXQt + labwc by default, GPU accelerated
  where the device allows it.
- **Files** — the Linux home folder in Android's file manager; localhost ports
  open in the browser.

The app sends nothing anywhere by itself. When you use the agent, your
conversations go to Anthropic; see the [privacy policy](PRIVACY.md).

## Install

Download the APK from [GitHub Releases](https://github.com/xlulx/Pagurus/releases)
and open it on the device (Android 8 or later, 64-bit ARM only). Updates are
installed the same way, over the old version.

Each release has a `SHA256SUMS.txt` to check the download. Release APKs are
signed with a certificate whose SHA-256 fingerprint is
`69:04:6A:A9:B5:9E:EC:FF:4D:10:89:79:E7:A8:06:55:32:1C:D1:A6:65:83:B2:68:B3:EC:A2:3F:94:AE:90:83`
(`apksigner verify --print-certs Pagurus-x.y.z.apk` prints it).

On Android 12 and later, Android may stop long-running Linux processes in the
background ("phantom processes"); Settings in the app explains how to turn
that limit off.

Found a bug? [Open an issue](https://github.com/xlulx/Pagurus/issues/new/choose).
Security problems: see [SECURITY.md](SECURITY.md).

## Development

Requirements: JDK 17 or later, the Android SDK (platform 37.2), NDK
30.0.16248370 and gawk (for the proot build). Android Studio installs them; on the command line, point
`ANDROID_HOME` (or `local.properties`) at the SDK.

```bash
./gradlew assembleDevDebug        # build the dev APK
./gradlew testDevDebugUnitTest testDebugUnitTest  # unit tests (app; libraries)
./gradlew lintDevDebug            # lint
./gradlew installDevDebug         # install on a connected device
```

### Code from other projects

`tools/upstream-sync` manages the code in `third_party/` and our patches to it
(see [THIRD_PARTY.md](THIRD_PARTY.md)):

```bash
tools/upstream-sync status             # what changed upstream since our copy
tools/upstream-sync update droiddeck   # move to upstream's latest commit
tools/upstream-sync check              # do all patches still apply?
python3 -m unittest discover -s tools/tests
```

### proot

`:runtime` builds proot from `third_party/droiddeck` with our patches (task
`buildProot`) and packages it as `libproot.so` and `libproot-loader.so`. The
build downloads termux/proot and talloc; on a host that can reach GitHub only
over git, clone termux/proot, check out the commit in `source.env` and set
`pagurus.prootSourceDir=/path/to/checkout` in `~/.gradle/gradle.properties`.

### Flavors

| Flavor | App name | Package | Built by |
|---|---|---|---|
| `dev`  | Pagurus Dev | `io.github.xlulx.pagurus.dev` | Locally and by CI, for testing |
| `prod` | Pagurus     | `io.github.xlulx.pagurus`     | The Release workflow only |

Both can be installed side by side and keep separate data. Test builds are
signed with the intentionally public `app/keystores/dev.jks`.

The app name and application id are set only in `gradle.properties`
(`pagurus.appName`, `pagurus.applicationId`), so the final name can replace
the working name in one place.

### Continuous integration

`.github/workflows/ci.yml` builds the dev APK and runs the unit tests and lint
on pull requests and on pushes to `main` that change code (not
documentation-only pushes), and when started by hand. The APK is kept as a
workflow artifact for 14 days.

### Releases

A release is a pull request with the `release` label: it sets
`pagurus.version` in `gradle.properties` and adds the version's section to
[CHANGELOG.md](CHANGELOG.md). Only maintainers can add the label, so other
pull requests never release anything. Merging it runs `.github/workflows/release.yml`, which runs the tests, builds the signed
`Pagurus-x.y.z.apk` and publishes it as a GitHub release with that section as
its notes. The workflow can also be started by hand (**Actions → Release → Run
workflow**) or by pushing a `v*` tag. The version code comes from the version
(`1.2.3` → `10203`), so it always grows; local builds are named
`<version>-dev`.

The release key is **not** stored in the repository. It lives in the
`release` environment (secrets `RELEASE_KEYSTORE_BASE64` and
`RELEASE_KEYSTORE_PASSWORD`), which only `main` and `v*` tags may use, and
only the job that builds and signs the APK reads it. Each release also has a
`SHA256SUMS.txt`.

## Architecture

```
app/          Application, navigation, theme
core/         Shared helpers, settings, logging
runtime/      Rootfs management, launchers (proot, fast path, native), processes
terminal/     Terminal emulator and its Compose wrapper
agent/        AgentHarness, the Claude Code bridge, chat, approvals, sessions
adb/          Wireless debugging pairing, loopback adb, phantom process fix
storage/      DocumentsProvider for the Linux home folder
native/       C code built with CMake (by :runtime)
rootfs/       Debian arm64 rootfs build (mmdebstrap) and its overlay
docs/         Design notes (rootfs updates, fast path)
third_party/  Code taken from other projects, unmodified (see THIRD_PARTY.md)
patches/      Our changes to third_party code, as patch files
```

- Only `arm64-v8a` is built. Native libraries are 16 KB page aligned.
- Native executables are packaged as `lib*.so` and run from the app's native
  library directory (Android 10+ allows exec only from there), so native
  libraries are extracted on install (`useLegacyPackaging = true`).
- Code taken from other projects stays unmodified in `third_party/`; our
  changes live as patch files in `patches/`. See
  [THIRD_PARTY.md](THIRD_PARTY.md).

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md).

## License

Copyright (C) 2026 xlulx

This program is free software: you can redistribute it and/or modify it under
the terms of the GNU General Public License as published by the Free Software
Foundation, either version 3 of the License, or (at your option) any later
version. See [LICENSE](LICENSE) for the full text.

Claude Code is not part of this project and is not distributed with it: the
app installs Anthropic's official CLI inside the Linux environment when you
ask for it, under Anthropic's own terms. Pagurus is not affiliated with or
endorsed by Anthropic.
