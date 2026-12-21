# Pagurus

A development kit for Android: a real Linux environment with a terminal,
coding agents and a KDE Plasma desktop, and, step by step, a file browser and
a code editor. Open source, no root needed, built for tablets and phones.

> **Status: alpha.** Linux, the terminal, the agent chat and the desktop
> work; the rest is on the way. Back up anything important in the Linux
> environment.

Pagurus is the genus of the hermit crab, which lives in a shell it did not
build: Pagurus runs Debian inside Android.

## Features

| | |
|---|---|
| **Linux** | Debian trixie (arm64) without root, under a patched and faster proot. One tap to install; updates and resets keep your home folder, Settings shows how much space it takes and backs it up to a file (without the agent's sign-in), and the home folder also shows in Android's Files app and other apps' file pickers. |
| **Terminal** | Tabs, hardware keyboard shortcuts, copy and paste; sessions keep running in the background, and with the screen off when notifications are allowed: the notification shows what runs (close terminals you no longer need, since an open one keeps the CPU awake). |
| **Agents** | Claude Code, installed inside Linux and signed in with your Claude account (Pro or Max), in a chat screen: streaming replies, tool calls with their output or diff, a permission card before changes, attached files. Each conversation has its own folder; several can work at once. More agents later. |
| **Desktop** | KDE Plasma inside Linux, installed from the Desktop tab (about 500 MB to download, 2 GB on disk), with Dolphin, Konsole, Kate, Gwenview, Okular and Ark. Two shells, switched in one tap with apps kept open: the desktop shell (the default, landscape) and Plasma Mobile (turns with the device). Android's keyboard types into Linux apps, with its suggestions outside password fields. Touch works directly or as a touchpad (tap to click, long press to drag, two fingers to scroll, pinch to zoom). The size follows Android's on tablets and in the mobile shell, and can be set by hand. Drawn without the GPU for now, so heavy apps are slow. |
| **Device control** | Off by default (Android 11+): pair with wireless debugging once, and the agent can run adb commands on the device, with a permission card like its other tools. See the [threat model](docs/threat-model.md). |
| **Layout** | One place at a time, by swipe or tab: the tabs at the bottom on phones, at the top on tablets; installs show their progress and can be stopped; light and dark themes. |

Planned: file browser, code editor, the GPU and sound for the desktop, agents
that see and use the desktop, and more speed.

The app sends nothing anywhere by itself. When you use an agent, your
conversations go to its provider; see the [privacy policy](PRIVACY.md).

## Install

Download the APK from [Releases](https://github.com/xlulx/Pagurus/releases)
and open it on the device (Android 8 or later, 64-bit ARM). Install updates
the same way, over the old version.

Check the download with the release's `SHA256SUMS.txt`. Release APKs are
signed with the certificate
`69:04:6A:A9:B5:9E:EC:FF:4D:10:89:79:E7:A8:06:55:32:1C:D1:A6:65:83:B2:68:B3:EC:A2:3F:94:AE:90:83`
(SHA-256; `apksigner verify --print-certs Pagurus-x.y.z.apk`).

On Android 12 and later, Android may stop long-running Linux processes in the
background; Settings in the app explains how to turn that limit off. Other
things Android does not allow, and ways around them: [limitations](docs/limitations.md).

Bugs: [open an issue](https://github.com/xlulx/Pagurus/issues/new/choose).
Security problems: [SECURITY.md](SECURITY.md).

## Development

Requirements: JDK 17+, Android SDK (platform 37.2), NDK 30.0.16248370, gawk, and a C compiler (`cc`) for the unit tests.
Point `ANDROID_HOME` or `local.properties` at the SDK.

```bash
./gradlew assembleDevDebug                        # dev APK
./gradlew testDevDebugUnitTest testDebugUnitTest  # unit tests
./gradlew lintDevDebug                            # lint
python3 -m unittest discover -s tools/tests       # tool tests
```

| Flavor | App | Package | Built by |
|---|---|---|---|
| `dev`  | Pagurus Dev | `io.github.xlulx.pagurus.dev` | Locally and CI; signed with the public `app/keystores/dev.jks` |
| `prod` | Pagurus     | `io.github.xlulx.pagurus`     | The Release workflow only |

**proot** is built from `third_party/droiddeck` with our patches and packaged
as `libproot.so`. The build downloads termux/proot and talloc; offline, check
out termux/proot at the commit in `source.env` and set
`pagurus.prootSourceDir` in `~/.gradle/gradle.properties`.

**Code from other projects** stays unmodified in `third_party/<project>/src/`;
our changes are patch files in `third_party/<project>/patches/`, managed with
`tools/upstream-sync` (`status`, `update <name>`, `check`). See
[THIRD_PARTY.md](THIRD_PARTY.md).

**CI** builds the dev APK and runs tests and lint on pull requests and code
pushes to `main`.

**Releases** are pull requests labelled `release` that change only
`pagurus.version` in `gradle.properties` and add the version's section to
[CHANGELOG.md](CHANGELOG.md). Merging one runs the Release workflow: tests,
signed APK, GitHub release. The release key lives only in the repository's
`release` environment.

### Layout

```
app/          Application, navigation, UI
runtime/      Rootfs, launchers (proot, fast path), processes, C code
terminal/     Terminal emulator and its Compose wrapper
agent/        Agent bridge, chat, permissions, conversations
adb/          Device settings help, wireless debugging (Kadb)
storage/      The Linux home folder in Android's file manager
desktop/      The Wayland desktop: compositor, Vulkan renderer, screen
guest/        The Linux side: rootfs build, desktop, selftest and bench scripts, bench results
docs/         Design notes
tools/        Host tools (upstream sync, release, components) and their tests
third_party/  Code from other projects, unmodified, with our patches
```

Only `arm64-v8a` is built; native libraries are 16 KB page aligned. Native
executables ship as `lib*.so` and run from the native library directory.

Contributing: [CONTRIBUTING.md](CONTRIBUTING.md).

## License

Copyright (C) 2026 xlulx

Pagurus is free software under the GNU General Public License, version 3 or
later. See [LICENSE](LICENSE). Files derived from DroidDeck's compositor are
under version 3 only; see [THIRD_PARTY.md](THIRD_PARTY.md).

Claude Code is not part of Pagurus and is not distributed with it: the app
installs Anthropic's official CLI inside the Linux environment when you ask
for it, under Anthropic's terms. Pagurus is not affiliated with or endorsed by
Anthropic.
