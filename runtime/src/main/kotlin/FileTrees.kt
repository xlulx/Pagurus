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

object FileTrees {
    /**
     * A rootfs holds absolute links (e.g. `etc/mtab -> /proc/self/mounts`) that [File.deleteRecursively] would follow
     * out of it.
     */
    fun deleteRecursively(root: File) {
        val path = root.toPath()
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            Files.delete(path)
            return
        }
        openUp(path)
        // walkFileTree does not follow symlinks unless asked to.
        Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                // The walker opens a folder before it visits it: its subfolders are opened up first.
                Files.newDirectoryStream(dir).use { entries ->
                    for (entry in entries) if (Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) openUp(entry)
                }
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

    /** So that it can be listed and emptied, whatever mode the archive or the guest gave it. */
    private fun openUp(dir: Path) {
        dir.toFile().setWritable(true, true)
        dir.toFile().setExecutable(true, true)
        dir.toFile().setReadable(true, true)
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
