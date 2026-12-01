package io.github.xlulx.pagurus.runtime

import java.io.File

/** Files in the rootfs that follow the device and are rewritten at every start. */
object GuestFiles {
    /** Used when Android reports no DNS servers (e.g. no network yet). */
    val FALLBACK_DNS = listOf("1.1.1.1", "8.8.8.8")

    fun resolvConf(servers: List<String>): String {
        val usable = servers.map { it.trim().substringBefore('%') }.filter { it.isNotEmpty() }.distinct()
        return (usable.ifEmpty { FALLBACK_DNS }).joinToString("") { "nameserver $it\n" }
    }

    /**
     * Writes /etc/resolv.conf for [servers]. A symlink there (some images point
     * it into /run) is replaced by a file rather than followed.
     */
    fun writeResolvConf(rootfs: File, servers: List<String>) {
        val file = File(rootfs, "etc/resolv.conf")
        val text = resolvConf(servers)
        if (!java.nio.file.Files.isSymbolicLink(file.toPath()) && file.isFile && file.readText() == text) return
        java.nio.file.Files.deleteIfExists(file.toPath())
        file.writeText(text)
    }

    /**
     * Installs an app-provided tool as /usr/local/bin/[name], executable,
     * when it differs from what is there. A symlink there is replaced.
     */
    fun installTool(rootfs: File, name: String, content: ByteArray) {
        val file = File(rootfs, "usr/local/bin/$name")
        val path = file.toPath()
        if (!java.nio.file.Files.isSymbolicLink(path) && file.isFile && file.readBytes().contentEquals(content)) return
        file.parentFile?.mkdirs()
        java.nio.file.Files.deleteIfExists(path)
        file.writeBytes(content)
        file.setExecutable(true, false)
    }
}
