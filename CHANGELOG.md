# Changelog

Each version's section is its release notes on GitHub. To release a version,
open a pull request that sets `pagurus.version` in `gradle.properties`, adds
its section here and has the `release` label; merging it builds and publishes
the signed APK.

## 0.2.0 — 2026-12-01

A new chat: conversations you can come back to, the model and effort at your fingertips, replies in Markdown, and a Linux environment with the usual developer tools.

**This is still an alpha.** Expect rough edges, and back up anything important in the Linux environment.

### What's new

- **Conversations** — the side menu (≡) lists your conversations by date; tap one to continue it, long-press to rename or delete it. The last conversation comes back when you open the app.
- **Work goes on in the background** — switching to another conversation does not stop the agent. Up to three conversations can work at once, and the notification tells you when one waits for your permission.
- **Model, effort and permissions per conversation** — tap the model name at the top to change them. A new chat starts with your last choices. (They are no longer in Settings.)
- **Usage** — the ring at the top shows how much of your 5-hour and weekly limits is used, and how full the conversation's context is.
- **Replies in Markdown** — headings, lists, tables, and code blocks with syntax highlighting and a copy button. The button under a reply copies all of it.
- **A calmer chat** — your message moves to the top and the reply is written below it, coming in smoothly; the chat stays put while you read, and ↓ takes you to the end.
- **New message box** — send with ↑, or Enter on a keyboard (Shift+Enter for a new line); stop with ■. You can write while the agent works: your message waits until the agent's next step, or tap *Send now*.
- **Task list** — when the agent plans its work, its tasks show above the message box.
- **Developer tools** — new installs come with Python 3 (pip, venv), gcc and make, Node.js with npm, and wget. On an existing install, add them in the terminal: `apt-get install -y python3 python3-pip python3-venv build-essential nodejs npm wget`
- The agent knows the environment it runs in (proot on Android: no systemd or Docker, how to open localhost servers, and so on).

### Install

Download `Pagurus-0.2.0.apk` below and open it on the device; it installs over 0.1.0 and keeps your Linux environment and conversations. Android 8 or later, 64-bit ARM only. `SHA256SUMS.txt` lets you check the download; the signing certificate's fingerprint is in the [README](https://github.com/xlulx/Pagurus#install).

### Known limits

- proot is slower than native Linux, especially for disk-heavy work; a faster path is planned.
- No attachments in the chat yet.
- The task list relies on a Claude Code option that is not documented; if an update removes it, the list just does not show.
- No desktop yet.

### Privacy

Pagurus sends nothing by itself. When you use the agent, your conversations go to Anthropic; see the [privacy policy](https://github.com/xlulx/Pagurus/blob/main/PRIVACY.md). Pagurus is not affiliated with or endorsed by Anthropic.

Found a bug? [Open an issue](https://github.com/xlulx/Pagurus/issues/new/choose).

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
