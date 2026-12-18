# Changelog

Each version's section is its release notes on GitHub. To release a version,
open a pull request that sets `pagurus.version` in `gradle.properties`, adds
its section here and has the `release` label; merging it builds and publishes
the signed APK.

## 0.6.1 — 2026-12-18

Security fixes for the desktop, the keyboard and the agent's conversations.

- The desktop refuses Linux apps that misuse its window protocol, instead of crashing or slowing down; only the app in front can use the clipboard.
- Android's keyboard stops suggesting and learning as soon as a desktop text field turns into a password field.
- A reopened conversation never turns on "Accept everything" by itself; it keeps its other modes.
- Malformed conversation files no longer crash the chat or empty the list of conversations.
- File links in replies are no longer handed to other apps, and files with `%` in their names open.

## 0.6.0 — 2026-12-18

A KDE Plasma desktop inside Linux, a layout for tablets, and installs that show their progress.

**This is still an alpha.** Expect rough edges, and back up anything important in the Linux environment.

### What's new

- **Desktop** — KDE Plasma runs inside Linux. Install it from the Desktop tab (about 500 MB to download, 2 GB on disk); it comes with Dolphin, Konsole, Kate, Gwenview, Okular and Ark. The desktop shell and Plasma Mobile switch in one tap, with apps kept open. It is drawn without the GPU for now, so heavy apps are slow.
- **Typing and touch on the desktop** — Android's keyboard types into Linux apps, with its suggestions outside password fields. Touch works directly or as a touchpad: tap to click, long press to drag, two fingers to scroll, pinch to zoom.
- **Tablets** — one place at a time, as on phones, with the tabs at the top; the desktop is sized like Android's own text.
- **Installs** — installing Linux, the agent or the desktop shows one percentage and a Stop button.
- **Diagnostics** — Settings shows the CPU time of the app and of Linux, and how long the phone was kept awake.
- **Look** — blue-tinted surfaces, a glow and faint waves; the places are in the order Terminal, Desktop, Agent, Settings; terminal tabs are bigger.

### Fixes

- Updates, resets and restores stop terminals, chats and the desktop first, and roll back if they fail.
- A home backup is restored only once all of it has been read.
- DNS servers that refuse the check or need a zone are kept.
- A chat message stays in the conversation it was written in, and nothing unsent is lost.
- Device commands run only under the permission they were approved with.

## 0.5.1 — 2026-12-11

Faster commands in the Linux environment, and fixes for hard links and DNS.

- Commands that start many short processes, such as shell scripts and `git status`, run up to 5× faster.
- `npm install`, `rm -r` and `git clone --local` no longer fail on hard links.
- The Linux environment uses only the DNS servers that answer it.
- Programs no longer leave a temporary file in `/tmp` each time they start.
- `pagurus-bench` tests ripgrep, npm, pip and Gradle, and repeats each test.

**This is still an alpha.** Expect rough edges, and back up anything important in the Linux environment.

## 0.5.0 — 2026-12-09

The Linux home folder in Android's file manager, backups, and long jobs that keep running with the screen off.

**This is still an alpha.** Expect rough edges, and back up anything important in the Linux environment.

### What's new

- **Linux files in Android** — the home folder shows up in Android's file manager and file pickers as Pagurus, so other apps can open, save and share files there.
- **Back up and restore** — Settings, Linux environment: save the home folder to a single file and restore it later. The agent's sign-in is left out of the backup.
- **Disk usage** — a coloured bar shows how much space the system, your home folder and leftovers take. Leftovers can be cleaned up, and the environment can be reset or removed, each after a confirmation.
- **Keeps running with the screen off** — with notifications on, terminals and the agent keep working while the phone sleeps; the notification shows what is running and can stop it. Settings, General, Background has the switch, along with battery and Android 12+ tips.
- **Diagnostics file** — Settings, General, About saves app, device and Linux details, a self-test and the app's log to one text file for problem reports. Nothing is sent; attach it yourself.

### Fixes

- Scrolling the terminal up or down switched to another page when the finger drifted sideways.
- Scrolling past the end of the terminal tabs switched to another page.

## 0.4.0 — 2026-12-05

Attach files in the chat, get files back from the agent, and, if you allow it, let the agent work on the device itself.

**This is still an alpha.** Expect rough edges, and back up anything important in the Linux environment.

### What's new

- **Attach files** — the paper clip in the message box adds files from your device. They are copied into the conversation's folder, and the message shows them as a block. The agent gets their paths.
- **Files from the agent** — when the agent links a file it made, the chat shows a card with its size: open it in another app, share it, or save it to your device.
- **Device control** (Android 11 and later, off by default) — in Settings, Agent tab, pair Pagurus with Wireless debugging once: tap Pair and type the code into Pagurus' notification. The agent can then run adb commands on the device, such as listing or installing apps, with a permission card like its other tools. Pagurus keeps the pairing key to itself; the Linux environment never gets it. The switch is off again after the app restarts, and turning it off also turns Wireless debugging off. Read the [threat model](https://github.com/xlulx/Pagurus/blob/main/docs/threat-model.md) before turning it on.
- **Thinking summaries** — the agent's thinking shows as short summaries instead of empty blocks.
- **Settings in tabs** — General, Linux environment and Agent.
- **A new bottom bar** — Agent, Terminal and Settings in one rounded strip. On phones, swipe to move between them.
- **A new app icon** — a hermit crab's shell.

### Fixes

- After swiping to another place, the keyboard stayed open and kept typing into the page left behind.
- After opening a file or another app from the chat, the keyboard came back by itself.

## 0.3.0 — 2026-12-04

You and the agent now work as a regular user with sudo, each conversation gets its own folder, and the agent can work without asking.

**This is still an alpha.** Expect rough edges, and back up anything important in the Linux environment.

### What's new

- **A user instead of root** — terminals and the agent run as the user `pagurus`, in `/home/pagurus`. Use `sudo` for what needs root, such as `sudo apt install`; it asks no password. This needs Debian rootfs 4: Settings offers the update. The first time Pagurus starts with it, your projects, conversations and the agent's sign-in move from /root to /home/pagurus. With an older rootfs, everything runs as root as before.
- **A folder for each conversation** — a new conversation works in its own folder, `~/agents/…`. Deleting the conversation deletes its folder and the files in it. Earlier conversations go on in the home folder.
- **Accept everything** — a new permission mode: the agent runs commands and changes files without asking, with sudo too. Ask first stays the default, and the first time you choose it Pagurus explains what it means. Needs rootfs 4.
- **The terminal follows the app's theme** — light, dark and Material You, with tabs and extra keys to match.
- **Run test** in Settings runs `pagurus-selftest` and says "All checks passed." or shows the checks that failed.
- Updating the Linux environment now keeps /home as well as /root.

### Fixes

- With the fast path on, terminals opened in / instead of the home folder.

### Install

Download `Pagurus-0.3.0.apk` below and open it on the device; it installs over 0.2.2 and keeps your Linux environment and conversations. Then update to rootfs 4 in Settings to run as the user. Android 8 or later, 64-bit ARM only. `SHA256SUMS.txt` lets you check the download; the signing certificate's fingerprint is in the [README](https://github.com/xlulx/Pagurus#install).

### Known limits

- Starting programs is still slower than in native Linux; the fast path speeds up file access, not program start.
- Updating the Linux environment removes packages you installed with apt and changes outside the home folders.
- No attachments in the chat yet.
- The task list relies on a Claude Code option that is not documented; if an update removes it, the list just does not show.
- No desktop yet.

### Privacy

Pagurus sends nothing by itself. When you use the agent, your conversations go to Anthropic; see the [privacy policy](https://github.com/xlulx/Pagurus/blob/main/PRIVACY.md). Pagurus is not affiliated with or endorsed by Anthropic.

## 0.2.2 — 2026-12-04

A simpler chat header and a lower bottom bar.

**This is still an alpha.** Expect rough edges, and back up anything important in the Linux environment.

### What's new

- **⋮ menu** — the side menu is gone. ⋮ at the top right opens New chat and Conversations. Conversations shows your earlier conversations in place of the chat; ✕ or back returns. Long press a conversation to rename or delete it, as before.
- **Panels below the header** — tap the model name for model, effort and permissions, or the ring for usage; each opens in a panel right below it.
- **Lower bottom bar** — on phones the bottom bar is shorter and shows icons only, leaving more room for the chat and terminal.

### Fixes

- Model, effort and permission choices could stop responding after the options were dragged fully open; they now open in a panel that always takes taps.
- A new model or effort now shows at once; before, the next choice could undo it.
- Usage no longer shows numbers from an earlier window: a limit whose reset time has passed reads 0% until your next message, and the "Updated" line is gone.

### Install

Download `Pagurus-0.2.2.apk` below and open it on the device; it installs over 0.2.1 and keeps your Linux environment and conversations. Android 8 or later, 64-bit ARM only. `SHA256SUMS.txt` lets you check the download; the signing certificate's fingerprint is in the [README](https://github.com/xlulx/Pagurus#install).

### Known limits

- Starting programs is still slower than in native Linux; the fast path speeds up file access, not program start.
- No attachments in the chat yet.
- The task list relies on a Claude Code option that is not documented; if an update removes it, the list just does not show.
- No desktop yet.

### Privacy

Pagurus sends nothing by itself. When you use the agent, your conversations go to Anthropic; see the [privacy policy](https://github.com/xlulx/Pagurus/blob/main/PRIVACY.md). Pagurus is not affiliated with or endorsed by Anthropic.

## 0.2.1 — 2026-12-03

Faster file access in Linux, updates of the Linux environment from Settings, and your phone's files at /sdcard.

**This is still an alpha.** Expect rough edges, and back up anything important in the Linux environment.

### What's new

- **Fast path** — file access in Linux is much faster: on our test device `find` over /usr took half the time and `tar` an eighth. Pagurus checks it on your device first and keeps plain proot where the check fails. Turn it off in Settings → Fast path; starting programs costs the same either way.
- **Update the Linux environment** — when a newer Debian rootfs is available, Settings offers it. Your home folder (/root) stays: projects, conversations and the agent's sign-in. Packages you installed with apt and changes outside /root are removed, and the confirmation says so.
- **Your files at /sdcard** — turn on Settings → Shared storage and allow access to all files; the agent can then read and change your Download, Documents and other folders. Off by default.
- **`pagurus-selftest`** — run it in the terminal to check what the environment emulates (hard links, dpkg, git, the fast path). Its output is useful in a bug report.

### Fixes

- New files in Linux were private to their owner, which broke building packages with `dpkg-deb` and more; they now get Debian's usual permissions.
- The chat no longer jumps up when the keyboard opens in a new or almost empty conversation.
- The install screen no longer shows a wrong download size.

### Install

Download `Pagurus-0.2.1.apk` below and open it on the device; it installs over 0.2.0 and keeps your Linux environment and conversations. Android 8 or later, 64-bit ARM only. `SHA256SUMS.txt` lets you check the download; the signing certificate's fingerprint is in the [README](https://github.com/xlulx/Pagurus#install).

### Known limits

- Starting programs is still slower than in native Linux; the fast path speeds up file access, not program start.
- No attachments in the chat yet.
- The task list relies on a Claude Code option that is not documented; if an update removes it, the list just does not show.
- No desktop yet.

### Privacy

Pagurus sends nothing by itself. When you use the agent, your conversations go to Anthropic; see the [privacy policy](https://github.com/xlulx/Pagurus/blob/main/PRIVACY.md). Pagurus is not affiliated with or endorsed by Anthropic.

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
