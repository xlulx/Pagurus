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
        deleteEntry(root.toPath())
    }

    private fun deleteEntry(path: Path) {
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            pinDirectory(path).use { deleteContents(it.path, name = path.fileName.toString()) }
        }
        Files.deleteIfExists(path)
    }

    private fun deleteContents(path: Path, name: String) {
        try {
            Files.newDirectoryStream(path).use { entries ->
                for (entry in entries) deleteEntry(entry)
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

    private fun pinDirectory(path: Path): Directory {
        if (System.getProperty("java.vm.name") != "Dalvik") {
            // Host JVM tests run without android.system.Os.
            val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            if (!attrs.isDirectory) throw IOException("directory changed: $path")
            val dir = path.toFile()
            dir.setReadable(true, true)
            dir.setWritable(true, true)
            dir.setExecutable(true, true)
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
            if (mode and owner != owner) Os.chmod(directory.path, mode or owner)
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
