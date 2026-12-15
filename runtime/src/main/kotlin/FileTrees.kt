package io.github.xlulx.pagurus.runtime

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.security.MessageDigest

object FileTrees {
    /**
     * A rootfs holds absolute links (e.g. `etc/mtab -> /proc/self/mounts`) that [File.deleteRecursively] would follow
     * out of it.
     */
    fun deleteRecursively(root: File) {
        deleteEntry(root.toPath())
    }

    /** Resolve each parent from the pinned root. The final entry and its metadata share the same parent. */
    fun withPinnedParent(root: File, file: File, action: (File) -> Unit) {
        val relative = root.toPath().relativize(file.toPath())
        require(relative.toString().isNotEmpty() && relative.none { it.toString() == ".." })
        fun descend(parent: Path, index: Int) {
            withDirectory(parent, repair = false) { directory ->
                val child = directory.resolve(relative.getName(index))
                if (index == relative.nameCount - 1) action(child.toFile()) else descend(child, index + 1)
            }
        }
        descend(root.toPath(), 0)
    }

    private fun deleteEntry(path: Path) {
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            withDirectory(path, repair = true) { directory ->
                Files.newDirectoryStream(directory).use { entries ->
                    for (entry in entries) deleteEntry(entry)
                }
            }
        }
        Files.deleteIfExists(path)
    }

    // O_PATH opens even mode-000 directories. Keep the descriptor through traversal so a
    // replacement link cannot redirect either permission repair or child lookup.
    private const val O_PATH = 0x200000

    private fun withDirectory(path: Path, repair: Boolean, visit: (Path) -> Unit) {
        if (System.getProperty("java.vm.name") != "Dalvik") {
            // Host tests run without android.system.Os.
            if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) throw IOException("directory changed: $path")
            if (repair) {
                val dir = path.toFile()
                dir.setReadable(true, true)
                dir.setWritable(true, true)
                dir.setExecutable(true, true)
            }
            visit(path)
            return
        }
        try {
            val fd = Os.open(path.toString(), O_PATH or OsConstants.O_NOFOLLOW, 0)
            val pinned = try {
                ParcelFileDescriptor.dup(fd)
            } finally {
                Os.close(fd)
            }
            pinned.use {
                val directory = File("/proc/self/fd/${it.fd}")
                val mode = Os.fstat(it.fileDescriptor).st_mode
                if (!OsConstants.S_ISDIR(mode)) throw IOException("directory changed: $path")
                val owner = OsConstants.S_IRWXU
                if (repair && mode and owner != owner) Os.chmod(directory.path, mode or owner)
                visit(directory.toPath())
            }
        } catch (e: ErrnoException) {
            throw IOException("cannot open directory $path", e)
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
