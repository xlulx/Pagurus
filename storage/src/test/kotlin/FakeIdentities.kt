package io.github.xlulx.pagurus.storage

import io.github.xlulx.pagurus.runtime.LinuxFiles
import java.io.File
import java.nio.file.Files

/**
 * Inodes as the host gives them, with generations a test moves on, as when a later file takes an inode. Only files and
 * folders, as on a device.
 */
class FakeIdentities : (LinuxFiles.Entry) -> LinuxFiles.Identity? {
    private val generations = mutableMapOf<Long, Long>()

    /** Runs once, after the next file is looked at. */
    var afterLookup: (() -> Unit)? = null

    fun reuse(file: File) {
        val inode = inode(file)
        generations[inode] = (generations[inode] ?: 0) + 1
    }

    override fun invoke(entry: LinuxFiles.Entry): LinuxFiles.Identity? {
        if (!entry.isFile && !entry.isFolder) return null
        val inode = inode(entry.file)
        val identity = LinuxFiles.Identity(inode, generations[inode] ?: 0)
        afterLookup?.also { afterLookup = null }?.invoke()
        return identity
    }

    private fun inode(file: File) = Files.getAttribute(file.toPath(), "unix:ino") as Long
}
