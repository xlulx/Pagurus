package io.github.xlulx.pagurus.runtime

import java.io.File

/** Files in the rootfs that follow the device and are rewritten at every start. */
object GuestFiles {
    /** Used when Android reports no DNS servers (e.g. no network yet). */
    val FALLBACK_DNS = listOf("1.1.1.1", "8.8.8.8")

    fun resolvConf(servers: List<String>): String {
        val usable = servers.map { it.trim().substringBefore('%') }.filter { it.isNotEmpty() }.distinct()
        return (usable.ifEmpty { FALLBACK_DNS }).joinToString("") { "nameserver $it\n" } + "options timeout:2\n"
    }

    /**
     * Writes /etc/resolv.conf; a symlink there is replaced, not followed. Renamed into place, as running programs
     * reread it when it changes.
     */
    @Synchronized
    fun writeResolvConf(rootfs: File, servers: List<String>) {
        val file = File(rootfs, "etc/resolv.conf")
        val text = resolvConf(servers)
        if (!java.nio.file.Files.isSymbolicLink(file.toPath()) && file.isFile && file.readText() == text) return
        val temporary = File(file.parentFile, "resolv.conf.pagurus")
        temporary.writeText(text)
        java.nio.file.Files.move(temporary.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            java.nio.file.StandardCopyOption.ATOMIC_MOVE)
    }

    /** Installs a tool as /usr/local/bin/[name] when it changed; a symlink there is replaced. */
    fun installTool(rootfs: File, name: String, content: ByteArray) =
        installFile(File(rootfs, "usr/local/bin/$name"), content, executable = true)

    /** Writes [content] at [guestPath] (absolute) when it changed; a symlink there is replaced. */
    fun writeFile(rootfs: File, guestPath: String, content: ByteArray) =
        installFile(File(rootfs, guestPath.removePrefix("/")), content, executable = false)

    fun writePreload(rootfs: File, enabled: Boolean) {
        val file = File(rootfs, "etc/ld.so.preload")
        val path = file.toPath()
        val link = java.nio.file.Files.isSymbolicLink(path)
        val existing = if (!link && file.isFile) file.readText() else null
        val text = FastPath.preload(existing, enabled)
        if (!link && text == existing) return
        java.nio.file.Files.deleteIfExists(path)
        if (text != null) file.writeText(text)
    }

    private fun installFile(file: File, content: ByteArray, executable: Boolean) {
        val path = file.toPath()
        if (!java.nio.file.Files.isSymbolicLink(path) && file.isFile && file.readBytes().contentEquals(content)) return
        file.parentFile?.mkdirs()
        java.nio.file.Files.deleteIfExists(path)
        file.writeBytes(content)
        file.setReadable(true, false)
        if (executable) file.setExecutable(true, false)
    }
}
