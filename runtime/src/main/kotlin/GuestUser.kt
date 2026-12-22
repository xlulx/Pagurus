package io.github.xlulx.pagurus.runtime

import java.io.File

data class GuestUser(val name: String, val home: String) {
    val isRoot: Boolean get() = name == ROOT.name

    companion object {
        /** Everything ran as root before rootfs 4. */
        val ROOT = GuestUser("root", "/root")

        val PAGURUS = GuestUser("pagurus", "/home/pagurus")

        /** With the home /etc/passwd gives, as programs get it: runuser sets HOME to that. */
        fun of(rootfs: File): GuestUser {
            val passwd = File(rootfs, "etc/passwd")
            if (!passwd.isFile || !File(rootfs, "usr/bin/sudo").isFile) return ROOT
            val fields = passwd.useLines { lines -> lines.map { it.split(':') }.firstOrNull { it[0] == PAGURUS.name } } ?: return ROOT
            val home = fields.getOrNull(HOME_FIELD)?.takeIf { it.startsWith("/") }?.trimEnd('/')?.ifEmpty { null } ?: PAGURUS.home
            // A home in shared storage is not in the rootfs.
            val ready = listOf(home, PAGURUS.home).any { File(rootfs, it.removePrefix("/")).isDirectory }
            return if (ready) PAGURUS.copy(home = home) else ROOT
        }

        private const val HOME_FIELD = 5
    }
}
