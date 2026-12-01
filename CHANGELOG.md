# Changelog

Each version's section is its release notes on GitHub. To release a version,
open a pull request that sets `pagurus.version` in `gradle.properties`, adds
its section here and has the `release` label; merging it builds and publishes
the signed APK.

## 0.1.0 — 2026-12-01

The first public release of Pagurus: a Debian Linux environment for Android, without root, with a terminal and a chat with Claude Code running inside it.

**This is an alpha.** Expect rough edges, and back up anything important in the Linux environment.

### What works

- **Linux in one tap** — the app downloads Debian 13 (trixie, arm64), checks it and unpacks it. `apt install` works as usual.
- **Terminal** — tabs, physical keyboard shortcuts, copy and paste. Sessions keep running in the background.
- **Coding agent** — the app installs Claude Code inside the Linux environment and signs it in with your Claude account (Pro or Max). The chat shows streaming replies, tool calls as cards with their output or diff, and asks before every change or command by default: *Allow*, *Always in this session* or *Deny* with a reason.
- **Settings** — the agent's model and permission mode (ask first, accept edits, plan only, auto), Material You colours.
- On tablets, chat and terminal side by side; on phones, as tabs.

### Install

Download `Pagurus-0.1.0.apk` below and open it on the device. Android 8 or later, 64-bit ARM only. `SHA256SUMS.txt` lets you check the download; the signing certificate's fingerprint is in the [README](https://github.com/xlulx/Pagurus#install).

On Android 12 and later, Android may stop long-running Linux processes in the background ("phantom processes"). Settings in the app explains how to turn that limit off.

### Known limits

- proot is slower than native Linux, especially for disk-heavy work; a faster path is planned.
- No session list or attachments in the chat yet.
- No desktop yet.

### Privacy

Pagurus sends nothing by itself. When you use the agent, your conversations go to Anthropic; see the [privacy policy](https://github.com/xlulx/Pagurus/blob/main/PRIVACY.md). Pagurus is not affiliated with or endorsed by Anthropic.

Found a bug? [Open an issue](https://github.com/xlulx/Pagurus/issues/new/choose).
