package io.github.xlulx.pagurus.storage

import io.github.xlulx.pagurus.runtime.FileIdentities
import io.github.xlulx.pagurus.runtime.FileIdentity
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Inodes as the host gives them, with generations a test moves on, as when a later file takes an inode. Only files and
 * folders, as on a device.
 */
class FakeIdentities : FileIdentities {
    private val generations = mutableMapOf<Long, Long>()

    /** Runs once, after the next file is looked at. */
    var afterLookup: (() -> Unit)? = null

    fun reuse(file: File) {
        val inode = inode(file.toPath(), LinkOption.NOFOLLOW_LINKS)
        generations[inode] = (generations[inode] ?: 0) + 1
    }

    override fun of(file: File): FileIdentity? {
        val identity = if (Files.isSymbolicLink(file.toPath())) null else identity(file.toPath(), LinkOption.NOFOLLOW_LINKS)
        afterLookup?.also { afterLookup = null }?.invoke()
        return identity
    }

    override fun of(fd: Int): FileIdentity? = identity(Paths.get("/proc/self/fd/$fd"))

    private fun identity(path: Path, vararg options: LinkOption): FileIdentity? = try {
        if (!Files.isRegularFile(path, *options) && !Files.isDirectory(path, *options)) {
            null
        } else {
            val inode = inode(path, *options)
            FileIdentity(inode, generations[inode] ?: 0)
        }
    } catch (_: IOException) {
        null
    }

    private fun inode(path: Path, vararg options: LinkOption) = Files.getAttribute(path, "unix:ino", *options) as Long
}
