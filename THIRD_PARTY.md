# Third-party code

Every piece of code taken from another project is listed here with its
source, the exact commit it was taken from and its license. The copyright
notices at the top of taken files are kept.

How taken code is stored:

- The original files go unmodified under `third_party/<project>/src/`, with an
  `UPSTREAM` file next to them: source URL, commit, date, license, the list of
  files taken and a "Local modifications" summary.
- Our changes are patch files under `patches/<project>/`, applied in order at
  build time.

## Included

| Project | Taken | Commit | License | Patches |
|---|---|---|---|---|
| DroidDeck | `tools/proot` (proot patches, fast path, build script, benchmarks) | `72c8b8426d10` (2026-11-30) | GPL-3.0 | `patches/droiddeck/` |
| Termux | `terminal-emulator/src/main`, `terminal-view/src/main` (built from `libs/`) | `8629e632fcb9` (2026-09-26) | Apache-2.0 (Termux's LICENSE.md exception for these two libraries) | none |

DroidDeck's fast path library (`tools/proot/fastpath/fastpath.c`) is built
with a glibc cross compiler (`aarch64-linux-gnu-gcc`) and packaged as an
asset; the app installs it in the Linux environment as
`/usr/local/lib/libpagurus-fastpath.so`.

## Fetched at build time

DroidDeck's `tools/proot/build.sh` downloads these, checks their SHA-256
hashes (versions in `third_party/droiddeck/src/tools/proot/source.env`) and
links them into `libproot.so` and `libproot-loader.so`:

| Project | Source | License |
|---|---|---|
| PRoot (Termux fork) | https://github.com/termux/proot | GPL-2.0-or-later |
| talloc | https://www.samba.org/ftp/talloc/ | LGPL-3.0-or-later |

## Libraries

Maven dependencies that ship in the app (Android and Kotlin libraries from
Google and JetBrains are Apache-2.0 and are not listed one by one; this
includes JetBrains' `org.jetbrains:markdown` parser, which the Markdown
renderer uses):

| Library | Used for | License |
|---|---|---|
| AndroidX Annotation (`androidx.annotation:annotation`) | Annotations in the Termux terminal libraries | Apache-2.0 |
| Apache Commons Compress (`org.apache.commons:commons-compress`) | Reading the rootfs tar archive | Apache-2.0 |
| XZ for Java (`org.tukaani:xz`) | Decompressing the rootfs `.tar.xz` | 0BSD |
| Multiplatform Markdown Renderer (`com.mikepenz:multiplatform-markdown-renderer-m3`, `-code`) | Showing the agent's replies as Markdown | Apache-2.0 |
| Highlights (`dev.snipme:highlights`) | Syntax highlighting in code blocks (through the renderer's `-code` module) | Apache-2.0 |

## Icons

| Project | Taken | Commit | License |
|---|---|---|---|
| Material Symbols (Rounded) | Only the icons the app uses, as vector drawables in `app/src/main/res/drawable/ic_*.xml` and `terminal/src/main/res/drawable/ic_*.xml`; each names its source in a comment. Added with `tools/icons/material-symbols`, which removes the theme tint and changes nothing else | `10ecc1479061` of https://github.com/google/material-design-icons | Apache-2.0 |

## Planned

| Project | Source | License | What |
|---|---|---|---|
| DroidDeck | https://github.com/Droid-Deck/DroidDeck | GPL-3.0 | The native hook and the Wayland compositor. Its Kotlin agent and runtime code is a reference only |
| Kadb | `com.flyfishxu:kadb-android` (Maven) | verify | Wireless debugging pairing |

Last synced DroidDeck commit: see `third_party/droiddeck/UPSTREAM`.
