package io.github.xlulx.pagurus.runtime

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

/** File helpers that are safe on a Linux rootfs, which is full of symlinks. */
object FileTrees {
    /**
     * Deletes [root] and everything under it without ever following a symlink.
     *
     * A rootfs holds absolute symlinks such as `etc/mtab -> /proc/self/mounts`.
     * [File.deleteRecursively] follows symlinked directories, so on a rootfs it
     * could delete files outside it. This deletes the links themselves instead.
     */
    fun deleteRecursively(root: File) {
        val path = root.toPath()
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            Files.delete(path)
            return
        }
        // walkFileTree does not follow symlinks unless asked to.
        Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                // Make sure we can list and empty it, whatever mode the archive gave it.
                dir.toFile().setWritable(true, true)
                dir.toFile().setExecutable(true, true)
                dir.toFile().setReadable(true, true)
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(file)
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                Files.deleteIfExists(file)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                if (exc != null) throw exc
                Files.delete(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }

    /** Lower-case hex SHA-256 of everything [input] yields. */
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
