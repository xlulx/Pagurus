package io.github.xlulx.pagurus.runtime

import java.io.File

/**
 * How to run a command inside the rootfs with proot (the PROOT backend).
 *
 * Everything runs as proot's fake root (`-0`), with `--link2symlink` because
 * Android refuses hard links in app data. The guest command starts from an
 * empty environment (`env -i`), so nothing from Android's environment leaks in.
 */
data class ProotCommand(
    /** libproot.so in the app's native library directory. */
    val proot: File,
    /** libproot-loader.so next to it. */
    val loader: File,
    /** A private, writable directory for proot's own temporary files. */
    val tmpDir: File,
    val rootfs: File,
    val cwd: String = "/root",
    val binds: List<String> = DEFAULT_BINDS,
    val guestEnv: Map<String, String> = DEFAULT_GUEST_ENV,
) {
    /** The full command line: proot, its options, then [command] inside the guest. */
    fun argv(command: List<String>): List<String> = buildList {
        add(proot.path)
        add("--kill-on-exit")
        add("--link2symlink")
        add("-0")
        add("-r"); add(rootfs.path)
        add("-w"); add(cwd)
        for (bind in binds) {
            add("-b"); add(bind)
        }
        add("/usr/bin/env")
        add("-i")
        for ((key, value) in guestEnv) add("$key=$value")
        addAll(command)
    }

    /** Environment changes for the proot process itself (not the guest). */
    fun hostEnv(base: Map<String, String>): Map<String, String> = buildMap {
        putAll(base)
        // Android or a parent process may set these; they must not reach proot.
        for (key in listOf("LD_PRELOAD", "LD_LIBRARY_PATH", "LD_AUDIT")) remove(key)
        put("PROOT_LOADER", loader.path)
        put("PROOT_TMP_DIR", tmpDir.path)
    }

    companion object {
        val DEFAULT_BINDS = listOf(
            "/dev",
            "/proc",
            "/sys",
            "/dev/urandom:/dev/random",
            "/proc/self/fd:/dev/fd",
        )

        /**
         * /dev/stdin, /dev/stdout and /dev/stderr. proot resolves these once, at
         * start, so they only make sense when its standard streams are a terminal
         * (a terminal tab). For pipes it cannot bind them and warns
         * "can't sanitize binding"; /dev/fd/0..2 work either way.
         */
        val TERMINAL_BINDS = DEFAULT_BINDS + listOf(
            "/proc/self/fd/0:/dev/stdin",
            "/proc/self/fd/1:/dev/stdout",
            "/proc/self/fd/2:/dev/stderr",
        )

        val DEFAULT_GUEST_ENV = linkedMapOf(
            "HOME" to "/root",
            "USER" to "root",
            "LOGNAME" to "root",
            "SHELL" to "/bin/bash",
            // ~/.local/bin: where the Claude Code installer puts `claude`.
            "PATH" to "/root/.local/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
            "LANG" to "C.UTF-8",
            "TERM" to "xterm-256color",
            "TMPDIR" to "/tmp",
        )
    }
}
