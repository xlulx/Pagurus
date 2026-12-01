package io.github.xlulx.pagurus.runtime

import java.io.File

/**
 * Stand-ins for /proc files that Android does not let apps read (SELinux
 * denies /proc/stat, /proc/loadavg and others on recent versions). Tools such
 * as top, ps, free, uptime and some installers stop when they cannot read
 * them. Each fake is bound over the real path only when the real one is
 * unreadable; the values are fixed and plausible, as in DroidDeck and
 * proot-distro.
 */
object ProcFakes {
    data class Fake(val guestPath: String, val fileName: String, val content: String)

    val ALL = listOf(
        Fake(
            "/proc/stat", "stat",
            "cpu  0 0 0 0 0 0 0 0 0 0\ncpu0 0 0 0 0 0 0 0 0 0 0\nintr 0\nctxt 0\nbtime 0\n" +
                "processes 1\nprocs_running 1\nprocs_blocked 0\nsoftirq 0 0 0 0 0 0 0 0 0 0 0\n",
        ),
        Fake("/proc/loadavg", "loadavg", "0.12 0.07 0.02 2/165 765\n"),
        Fake("/proc/uptime", "uptime", "124.08 932.80\n"),
        Fake("/proc/version", "version", "Linux version 6.1.0-pagurus (pagurus@android) #1 SMP PREEMPT\n"),
        Fake(
            "/proc/vmstat", "vmstat",
            "nr_free_pages 136463\nnr_inactive_anon 2287\nnr_active_anon 20232\n" +
                "pgpgin 0\npgpgout 0\npswpin 0\npswpout 0\npgfault 0\npgmajfault 0\n",
        ),
        Fake("/proc/sys/kernel/cap_last_cap", "cap_last_cap", "40\n"),
        Fake("/proc/sys/kernel/overflowuid", "overflowuid", "65534\n"),
        Fake("/proc/sys/kernel/overflowgid", "overflowgid", "65534\n"),
        Fake("/proc/sys/fs/file-max", "file-max", "9223372036854775807\n"),
        Fake("/proc/sys/vm/overcommit_memory", "overcommit_memory", "0\n"),
    )

    /**
     * Writes the fakes for unreadable paths into [dir] and returns proot bind
     * specs (`HOST:GUEST`) for them. [readable] tells whether the device lets
     * the app read a path.
     */
    fun binds(dir: File, readable: (String) -> Boolean = ::canRead): List<String> {
        val missing = ALL.filterNot { readable(it.guestPath) }
        if (missing.isEmpty()) return emptyList()
        dir.mkdirs()
        return missing.map { fake ->
            val file = File(dir, fake.fileName)
            if (!file.isFile || file.readText() != fake.content) file.writeText(fake.content)
            "${file.path}:${fake.guestPath}"
        }
    }

    private fun canRead(path: String): Boolean = try {
        File(path).inputStream().use { it.read(); true }
    } catch (e: Exception) {
        false
    }
}
