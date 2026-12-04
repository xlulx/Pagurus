package io.github.xlulx.pagurus.runtime

import java.io.File

/** Who terminals and the agent run as in the guest, and their home. */
data class GuestUser(val name: String, val home: String) {
    val isRoot: Boolean get() = name == ROOT.name

    companion object {
        /** proot's fake root: everything ran as root before rootfs 4. */
        val ROOT = GuestUser("root", "/root")

        /** The user rootfs 4 and later have, with sudo for root. */
        val PAGURUS = GuestUser("pagurus", "/home/pagurus")

        /** [PAGURUS] when [rootfs] has the user, its home and sudo; [ROOT] for an older rootfs. */
        fun of(rootfs: File): GuestUser {
            val passwd = File(rootfs, "etc/passwd")
            val listed = passwd.isFile && passwd.useLines { lines -> lines.any { it.startsWith("${PAGURUS.name}:") } }
            val ready = listed && File(rootfs, PAGURUS.home.removePrefix("/")).isDirectory && File(rootfs, "usr/bin/sudo").isFile
            return if (ready) PAGURUS else ROOT
        }
    }
}
