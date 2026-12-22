package io.github.xlulx.pagurus.runtime

import java.io.File

/** Rewritten at every start. Links on the way lead where they do in Linux; one at a file's own name is replaced. */
object GuestFiles {
    val FALLBACK_DNS = listOf("1.1.1.1", "8.8.8.8")

    fun resolvConf(servers: List<String>): String {
        val usable = servers.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        return (usable.ifEmpty { FALLBACK_DNS }).joinToString("") { "nameserver $it\n" } + "options timeout:2\n"
    }

    /** Running programs reread it when it changes. */
    @Synchronized
    fun writeResolvConf(rootfs: File, servers: List<String>) =
        install(rootfs, "/etc/resolv.conf", resolvConf(servers).toByteArray(), FILE_MODE)

    fun installTool(rootfs: File, name: String, content: ByteArray) =
        install(rootfs, "/usr/local/bin/$name", content, PROGRAM_MODE)

    fun writeFile(rootfs: File, guestPath: String, content: ByteArray) = install(rootfs, guestPath, content, FILE_MODE)

    @Synchronized
    fun writePreload(rootfs: File, enabled: Boolean) = LinuxFiles(rootfs).use { linux ->
        val folder = linux.makeFolders("/etc", FOLDER_MODE)
        val there = linux.child(folder, PRELOAD)
        val existing = there?.takeIf { it.isFile }?.let { file -> file.read().use { it.readBytes().decodeToString() } }
        val text = FastPath.preload(existing, enabled)
        when {
            text != null -> if (text != existing) linux.write(folder, PRELOAD, text.toByteArray(), FILE_MODE)
            there != null && !there.isFolder -> linux.delete(there)
        }
    }

    private fun install(rootfs: File, guestPath: String, content: ByteArray, mode: Int) = LinuxFiles(rootfs).use { linux ->
        val folder = linux.makeFolders(guestPath.substringBeforeLast('/'), FOLDER_MODE)
        val name = guestPath.substringAfterLast('/')
        val there = linux.child(folder, name)
        val same = there != null && there.isFile && there.size == content.size.toLong() &&
            there.read().use { it.readBytes() }.contentEquals(content)
        if (!same) linux.write(folder, name, content, mode)
    }

    private const val PRELOAD = "ld.so.preload"
    private const val FILE_MODE = 0b110_100_100
    private const val PROGRAM_MODE = 0b111_101_101
    private const val FOLDER_MODE = 0b111_101_101
}
