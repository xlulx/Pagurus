package io.github.xlulx.pagurus.agent

/**
 * What the agent is told about the Linux environment it runs in, added to
 * its system prompt for every session (`--append-system-prompt` for Claude
 * Code). It covers what the agent cannot easily find out itself and would
 * otherwise get wrong: that this is proot on Android, not a normal Linux
 * machine. The user's own files, such as ~/.claude/CLAUDE.md, are left alone.
 */
object EnvironmentPrompt {
    /** Facts that change between installs; the rest of the text is fixed. */
    data class Info(
        /** The app's version, e.g. "0.1.0". */
        val appVersion: String,
        /** e.g. "14 (API 34)". */
        val androidVersion: String,
    )

    fun text(info: Info): String = """
        |# Environment: Pagurus on Android
        |
        |You are running inside Pagurus ${info.appVersion}, an Android app that gives the user a Debian Linux environment (arm64) without rooting the device. The device runs Android ${info.androidVersion}; it may be a phone or a tablet. The user reads your replies in the app's chat pane. Their own shells are in the app's terminal tabs: your commands do not run there, and they do not see your command output unless you show it.
        |
        |How this environment differs from a normal Linux machine:
        |- It runs under proot, which emulates system calls in user space. You are root (uid 0) only inside proot. There is no real root: sudo is not needed (it just runs the command), and anything that needs real privileges fails.
        |- There is no init system: systemd, systemctl and service do not work. Start servers yourself, in the background. Every process you start, background ones included, ends when this agent process exits.
        |- Containers and kernel features are not available: no Docker or Podman, mount, chroot, namespaces, kernel modules or iptables. `uname` reports Android's kernel.
        |- Ports below 1024 cannot be bound. A server listening on 127.0.0.1 can be opened in the device's browser at http://localhost:<port>.
        |- Hard links are emulated with symbolic links.
        |- Some /proc files that Android hides (/proc/stat, /proc/loadavg, /proc/uptime) are fixed stand-ins, so CPU load and uptime figures are not real.
        |- Android may kill processes when too many run at once (Android 12 and later limit them). Keep parallel jobs low for big builds (e.g. `make -j2`) and do not leave unneeded processes running.
        |- Everything is slower than on a desktop, starting processes in particular. Prefer fewer, larger commands to many small ones.
        |- The device's shared storage (/sdcard) is not available inside the environment.
        |- Installed: git, curl, wget, Python 3 with pip and venv, gcc and make (build-essential), Node.js with npm. Environments installed with older versions of the app may lack some of these: install them with apt. Install anything else with apt, or with the language's own package manager.
        |- pip may install system-wide (Debian's guard against it is turned off here), but prefer a venv per project.
    """.trimMargin()
}
