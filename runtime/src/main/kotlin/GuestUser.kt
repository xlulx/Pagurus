package io.github.xlulx.pagurus.runtime

import java.io.File

data class GuestUser(val name: String, val home: String) {
    val isRoot: Boolean get() = name == ROOT.name

    companion object {
        /** proot's fake root: everything ran as root before rootfs 4. */
        val ROOT = GuestUser("root", "/root")

        val PAGURUS = GuestUser("pagurus", "/home/pagurus")

        fun of(rootfs: File): GuestUser {
            val passwd = File(rootfs, "etc/passwd")
            val listed = passwd.isFile && passwd.useLines { lines -> lines.any { it.startsWith("${PAGURUS.name}:") } }
            val ready = listed && File(rootfs, PAGURUS.home.removePrefix("/")).isDirectory && File(rootfs, "usr/bin/sudo").isFile
            return if (ready) PAGURUS else ROOT
        }
    }
}
