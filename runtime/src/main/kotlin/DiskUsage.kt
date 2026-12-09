package io.github.xlulx.pagurus.runtime

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * Bytes the Linux environment takes: the system, the home folders (/home and /root), and files left over; and the
 * device storage they are on, [total] and [free].
 */
data class DiskUsage(val system: Long, val home: Long, val leftovers: Long, val free: Long, val total: Long = 0) {
    /** Everything else on the device: Android, other apps, their files. */
    val other: Long get() = (total - free - system - home - leftovers).coerceAtLeast(0)


    companion object {
        val HOME_FOLDERS = listOf("home", "root")

        fun measure(rootfs: File, leftovers: List<File>, freeOn: File): DiskUsage {
            val home = HOME_FOLDERS.sumOf { size(File(rootfs, it)) }
            return DiskUsage(
                system = size(rootfs) - home,
                home = home,
                leftovers = leftovers.sumOf { size(it) },
                free = freeOn.usableSpace,
                total = freeOn.totalSpace,
            )
        }

        /** Links count as themselves, not what they lead to; what cannot be read counts as nothing. */
        fun size(file: File): Long {
            val path = file.toPath()
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return 0
            var total = 0L
            Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (!attrs.isDirectory) total += attrs.size()
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult = FileVisitResult.CONTINUE

                override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult = FileVisitResult.CONTINUE
            })
            return total
        }
    }
}
