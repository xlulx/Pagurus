package io.github.xlulx.pagurus.runtime

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.AccessDeniedException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

object FileTrees {
    /**
     * A rootfs holds absolute links (e.g. `etc/mtab -> /proc/self/mounts`) that [File.deleteRecursively] would follow
     * out of it. Callers own these paths and may repair directory modes before removal.
     */
    internal fun deleteRecursively(root: File) {
        deleteEntry(root.toPath(), repair = true)
    }

    class GuestDirectory internal constructor(private val base: Path) {
        fun <T : Any> withParent(relative: String, action: (File) -> T): T? {
            val path = base.fileSystem.getPath(relative)
            require(!path.isAbsolute && relative.isNotEmpty() && path.none { it.toString() == "." || it.toString() == ".." })
            fun descend(directory: Path, index: Int): T? {
                val child = directory.resolve(path.getName(index))
                if (index == path.nameCount - 1) return action(child.toFile())
                val opened = openIfPresent(child) ?: return null
                return opened.use { descend(it.path, index + 1) }
            }
            return descend(base, 0)
        }
    }

    /** Resolve only the configured home as a guest path. Absolute link targets start at the pinned rootfs. */
    fun <T : Any> withGuestHome(rootfs: File, home: String, visit: (GuestDirectory) -> T): T? {
        val root = openIfPresent(rootfs.toPath()) ?: return null
        val parents = mutableListOf(root)
        val pending = ArrayDeque(home.split('/'))
        var links = 0
        fun outside(): Nothing = throw IOException("Home is outside the allowed Linux directories: $home")
        try {
            while (pending.isNotEmpty()) {
                when (val name = pending.removeFirst()) {
                    "", "." -> Unit
                    ".." -> {
                        if (parents.size == 1) outside()
                        parents.removeLast().close()
                    }
                    HardLinks.FOLDER -> outside()
                    else -> {
                        val entry = parents.last().path.resolve(name)
                        if (Files.isSymbolicLink(entry)) {
                            if (++links > 40) throw IOException("Too many links in Linux home: $home")
                            val target = Files.readSymbolicLink(entry)
                            if (target.isAbsolute) {
                                while (parents.size > 1) parents.removeLast().close()
                            }
                            target.toString().split('/').asReversed().forEach(pending::addFirst)
                        } else {
                            parents += openIfPresent(entry) ?: return null
                        }
                    }
                }
            }
            if (parents.size == 1) outside()
            return visit(GuestDirectory(parents.last().path))
        } finally {
            parents.asReversed().forEach { it.close() }
        }
    }

    private fun openIfPresent(path: Path): Directory? = try {
        pinDirectory(path, repair = false)
    } catch (_: NoSuchFileException) {
        null
    }

    fun entryAttributes(file: File): BasicFileAttributes? = try {
        Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    } catch (_: NoSuchFileException) {
        null
    }

    /** Holds a selected directory across validation of other deletion targets. */
    fun withDeletion(file: File, delete: (() -> Boolean) -> Unit) {
        val path = file.toPath()
        val entry = entryAttributes(file)
        if (entry == null) {
            delete { false }
            return
        }
        if (!Files.isWritable(path.parent)) throw AccessDeniedException(file.name)
        if (!entry.isDirectory) {
            delete { Files.deleteIfExists(path) }
            return
        }
        pinDirectory(path, repair = false).use { directory ->
            val key = Files.readAttributes(directory.path, BasicFileAttributes::class.java).fileKey()
            fun stillThere() {
                val current = entryAttributes(file)
                if (current != null && (!current.isDirectory || current.fileKey() != key)) {
                    throw IOException("Directory changed while deleting ${file.name}")
                }
            }
            delete {
                // Checked first too: one moved away and replaced is not emptied before the change is noticed.
                stillThere()
                deleteContents(directory.path, repair = false, name = file.name)
                stillThere()
                Files.deleteIfExists(path)
            }
        }
    }

    fun deleteUserEntry(file: File) = withDeletion(file) { remove -> remove() }

    private fun deleteEntry(path: Path, repair: Boolean) {
        if (entryAttributes(path.toFile())?.isDirectory == true) {
            pinDirectory(path, repair).use { deleteContents(it.path, repair, name = path.fileName.toString()) }
        }
        Files.deleteIfExists(path)
    }

    private fun deleteContents(path: Path, repair: Boolean, name: String) {
        try {
            Files.newDirectoryStream(path).use { entries ->
                for (entry in entries) deleteEntry(entry, repair)
            }
        } catch (e: DirectoryIteratorException) {
            val cause = e.cause
            if (cause is AccessDeniedException) throw AccessDeniedException(name)
            throw cause ?: e
        } catch (e: AccessDeniedException) {
            if (e.file == path.toString()) throw AccessDeniedException(name)
            throw e
        }
    }

    // O_PATH opens even mode-000 directories. Keep the descriptor through traversal so a
    // replacement link cannot redirect either permission repair or child lookup.
    private const val O_PATH = 0x200000

    private class Directory(val path: Path, private val descriptor: ParcelFileDescriptor? = null) : AutoCloseable {
        override fun close() {
            descriptor?.close()
        }
    }

    private fun pinDirectory(path: Path, repair: Boolean): Directory {
        if (System.getProperty("java.vm.name") != "Dalvik") {
            // Host JVM tests run without android.system.Os.
            val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            if (!attrs.isDirectory) throw IOException("directory changed: $path")
            if (repair) {
                val dir = path.toFile()
                dir.setReadable(true, true)
                dir.setWritable(true, true)
                dir.setExecutable(true, true)
            }
            return Directory(path)
        }
        val pinned = try {
            val fd = Os.open(path.toString(), O_PATH or OsConstants.O_NOFOLLOW, 0)
            try {
                ParcelFileDescriptor.dup(fd)
            } finally {
                Os.close(fd)
            }
        } catch (e: ErrnoException) {
            if (e.errno == OsConstants.ENOENT) throw NoSuchFileException(path.toString())
            if (e.errno == OsConstants.EACCES) throw AccessDeniedException(path.fileName.toString())
            throw IOException("cannot open directory $path", e)
        }
        try {
            val directory = File("/proc/self/fd/${pinned.fd}")
            val mode = Os.fstat(pinned.fileDescriptor).st_mode
            if (!OsConstants.S_ISDIR(mode)) throw IOException("directory changed: $path")
            val owner = OsConstants.S_IRWXU
            if (repair && mode and owner != owner) Os.chmod(directory.path, mode or owner)
            return Directory(directory.toPath(), pinned)
        } catch (e: Exception) {
            pinned.close()
            if (e is ErrnoException) throw IOException("cannot prepare directory $path", e)
            throw e
        }
    }

    fun sha256(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(1 shl 16)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun sha256(file: File): String = file.inputStream().buffered(1 shl 16).use { sha256(it) }
}
