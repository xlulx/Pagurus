package io.github.xlulx.pagurus.runtime

import java.io.File

/**
 * The proot command: fake root (`-0`), `--link2symlink` (no hard links in app data), and a guest environment from
 * scratch (`env -i`, umask 022), switching to [user] with runuser. With [fastPath], the guest gets what the fast path
 * library needs (see [FastPath]).
 */
data class ProotCommand(
    /** libproot.so in the app's native library directory. */
    val proot: File,
    /** libproot-loader.so next to it. */
    val loader: File,
    /** A private, writable directory for proot's own temporary files. */
    val tmpDir: File,
    val rootfs: File,
    val user: GuestUser = GuestUser.ROOT,
    val cwd: String = user.home,
    val binds: List<String> = DEFAULT_BINDS,
    val guestEnv: Map<String, String> = guestEnv(user),
    val fastPath: FastPath.Ids? = null,
) {
    /** The fast path is left out when a bind cannot be passed to it ('|' separates them). */
    val backend: RuntimeBackend
        get() = if (fastPath != null && binds.none { '|' in it }) RuntimeBackend.PROOT_FASTPATH else RuntimeBackend.PROOT

    /**
     * Where to start proot on the host: [cwd] in the rootfs (the rootfs itself if [cwd] is missing). The fast path
     * library reads the kernel's working directory, so proot's -w alone is not enough.
     */
    val hostCwd: File
        get() = File(rootfs, cwd.removePrefix("/")).takeIf { it.isDirectory } ?: rootfs

    private val fastPathKey: String by lazy { FastPath.key(rootfs.path, binds) }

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
        if (backend == RuntimeBackend.PROOT_FASTPATH && fastPath != null) {
            for ((key, value) in FastPath.guestEnv(rootfs.path, binds, fastPathKey, fastPath)) add("$key=$value")
        }
        addAll(UMASK_WRAPPER)
        // proot's fake root becomes the user; the environment above stays.
        if (!user.isRoot) addAll(listOf(RUNUSER, "-u", user.name, "--"))
        addAll(command)
    }

    /** Environment changes for the proot process itself (not the guest). */
    fun hostEnv(base: Map<String, String>): Map<String, String> = buildMap {
        putAll(base)
        // Android or a parent process may set these; they must not reach proot.
        for (key in listOf("LD_PRELOAD", "LD_LIBRARY_PATH", "LD_AUDIT", FastPath.PROOT_ENV)) remove(key)
        put("PROOT_LOADER", loader.path)
        put("PROOT_TMP_DIR", tmpDir.path)
        // The library in the guest checks that its tracer has this before it skips proot.
        if (backend == RuntimeBackend.PROOT_FASTPATH) put(FastPath.PROOT_ENV, fastPathKey)
    }

    companion object {
        /**
         * Android starts app processes with umask 077, which proot passes on: files would be private to their
         * owner (dpkg-deb refuses such package directories, and non-root users cannot read them). Debian's 022
         * instead, then the command.
         */
        val UMASK_WRAPPER = listOf("/bin/sh", "-c", "umask 022 && exec \"\$@\"", "sh")

        val DEFAULT_BINDS = listOf(
            "/dev",
            "/proc",
            "/sys",
            "/dev/urandom:/dev/random",
            "/proc/self/fd:/dev/fd",
        )

        /**
         * /dev/std* binds work only when proot's streams are a terminal; for pipes proot warns, while
         * /dev/fd/0..2 work either way.
         */
        val TERMINAL_BINDS = DEFAULT_BINDS + listOf(
            "/proc/self/fd/0:/dev/stdin",
            "/proc/self/fd/1:/dev/stdout",
            "/proc/self/fd/2:/dev/stderr",
        )

        const val RUNUSER = "/usr/sbin/runuser"

        fun guestEnv(user: GuestUser): Map<String, String> = linkedMapOf(
            "HOME" to user.home,
            "USER" to user.name,
            "LOGNAME" to user.name,
            "SHELL" to "/bin/bash",
            // ~/.local/bin: where the Claude Code installer puts `claude`.
            "PATH" to "${user.home}/.local/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
            "LANG" to "C.UTF-8",
            "TERM" to "xterm-256color",
            "TMPDIR" to "/tmp",
        )
    }
}
