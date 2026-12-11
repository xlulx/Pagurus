# Third-party code

Every piece of code taken from another project is listed here with its
source, the exact commit it was taken from and its license. The copyright
notices at the top of taken files are kept.

How taken code is stored:

- The original files go unmodified under `third_party/<project>/src/`, with an
  `UPSTREAM` file next to them: source URL, commit, date, license, the list of
  files taken and a "Local modifications" summary.
- Our changes are patch files under `third_party/<project>/patches/`, applied
  in order at build time.

## Included

| Project | Taken | Commit | License | Patches |
|---|---|---|---|---|
| DroidDeck | `tools/proot` (proot patches, fast path, build script, benchmarks) | `72c8b8426d10` (2026-11-30) | GPL-3.0 | `third_party/droiddeck/patches/`, `proot-patches/` |
| Termux | `terminal-emulator/src/main`, `terminal-view/src/main` (built from `third_party/termux/`) | `8629e632fcb9` (2026-09-26) | Apache-2.0 (Termux's LICENSE.md exception for these two libraries) | none |
| Wayland | `src`, `protocol/wayland.xml`, `COPYING` (release 1.26.0; libwayland-server built from `third_party/wayland/` into `desktop/`; `generated/` is made from `wayland.xml` by `tools/wayland-generate`) | `87cc8a8728a9` (2026-07-16) | MIT | none |
| wayland-protocols | `xdg-shell`, `linux-dmabuf-v1`, `viewporter`, `presentation-time`, `pointer-constraints-unstable-v1`, `relative-pointer-unstable-v1`, `text-input-unstable-v3`, `single-pixel-buffer-v1` XML, `COPYING` (release 1.50; code in `generated/` by `tools/wayland-generate`) | `3eab2dccf4bf` (2026-10-29) | MIT | none |
| wlr-protocols | `unstable/wlr-data-control-unstable-v1.xml` (code in `generated/` by `tools/wayland-generate`) | `1106a4a1c575` (2026-10-16) | HPND-sell-variant (notice in the XML) | none |
| libffi | `src` (common files, `aarch64`, `x86`), `include`, `LICENSE` (release 3.8.3, built from `third_party/libffi/` for libwayland) | `0051b11c9977` (2026-12-04) | MIT | none |
| xkeyboard-config | `COPYING` only: `desktop/src/main/assets/keymap.xkb` is its US layout (release 2.41), compiled by `tools/xkb-keymap` | `2426c5997e9f` (2024-02-05) | MIT AND HPND AND HPND-sell-variant | none |
| SPAKE2-Java | `src/main/java`, `LICENSE` (release 1.1.1, built from `third_party/spake2-java/spake2`) | `809ad7aa731f` (2026-06-06) | GPL-3.0 | none |

DroidDeck's fast path library (`tools/proot/fastpath/fastpath.c`) is built
with a glibc cross compiler (`aarch64-linux-gnu-gcc`) and packaged as an
asset; the app installs it in the Linux environment as
`/usr/local/lib/libpagurus-fastpath.so`.

## Derived code

Code we took from another project and now keep as our own, changed freely
and not synced (the project is still watched for fixes). Each file names its
source at the top.

| Files | Derived from | License |
|---|---|---|
| `desktop/src/main/cpp/compositor/` (except `renderer.h` and `compositor.h`, ours) | DroidDeck's Wayland compositor, `app/src/main/cpp/waylandcomp/src/compositor.c`, `wl_single_pixel.c` and `wl_clipboard.c` at `dc71f4b6b` | GPL-3.0-only |
| `desktop/src/main/cpp/android/vk_renderer.c`, `quad.vert`, `quad.frag` | DroidDeck's Wayland compositor, `vk_present.c`, `blend.vert` and `blend.frag` at `dc71f4b6b` | GPL-3.0-only |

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
| Kadb (`com.flyfishxu:kadb-android`) | Device control: wireless debugging pairing and adb commands. Its SPAKE2 dependency is published only on JitPack, so it is excluded and built from `third_party/spake2-java` instead | Apache-2.0 |
| Okio (`com.squareup.okio:okio`) | Kadb's I/O | Apache-2.0 |
| Bouncy Castle (`org.bouncycastle:bcprov-jdk18on`, `bcpkix-jdk18on`, `bcutil-jdk18on`) | Kadb's key and certificate handling | Bouncy Castle Licence (MIT) |
| HiddenApiBypass (`org.lsposed.hiddenapibypass:hiddenapibypass`) | Kadb reaches Android's built-in Conscrypt for the pairing TLS exporter | Apache-2.0 |
| curve25519-elisabeth, ed25519-elisabeth (`cafe.cryptography`) | Curve arithmetic for SPAKE2 | MIT |

## Icons

| Project | Taken | Commit | License |
|---|---|---|---|
| Material Symbols (Rounded) | Only the icons the app uses, as vector drawables in `app/src/main/res/drawable/ic_*.xml` and `terminal/src/main/res/drawable/ic_*.xml`; each names its source in a comment. Added with `tools/icons/material-symbols`, which removes the theme tint and changes nothing else | `10ecc1479061` of https://github.com/google/material-design-icons | Apache-2.0 |

## Planned

| Project | Source | License | What |
|---|---|---|---|
| DroidDeck | https://github.com/Droid-Deck/DroidDeck | GPL-3.0 | The native hook, and more of the Wayland compositor (see Derived code). Its Kotlin agent and runtime code is a reference only |

Last synced DroidDeck commit: see `third_party/droiddeck/UPSTREAM`.
