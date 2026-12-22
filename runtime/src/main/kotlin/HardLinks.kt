package io.github.xlulx.pagurus.runtime

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * App data has no hard links: proot's --link2symlink makes each name a symbolic link to a hidden `.l2s.` file,
 * which leads to the file itself. Those files live in one folder of the rootfs ([ProotCommand] passes it as
 * `PROOT_L2S_DIR`), out of the folders programs list: `git clone --local` copied them and failed.
 */
object HardLinks {
    const val ENV = "PROOT_L2S_DIR"
    const val FOLDER = ".l2s"
    private const val PREFIX = ".l2s."

    /** A file's own name is its hidden name with this added. */
    private const val FILE_SUFFIX = ".0002"

    /** Whether a link to [target] is one of a file's names, and not a link to programs in Linux. */
    fun isName(target: String): Boolean = target.substringAfterLast('/').startsWith(PREFIX)

    fun folder(rootfs: File): File = File(rootfs, FOLDER)

    /** proot falls back to the linked file's own folder when this one is missing. */
    fun prepare(rootfs: File) {
        folder(rootfs).mkdirs()
    }

    /** Deletes nothing if a folder could not be read. */
    fun removeUnreferenced(rootfs: File, homes: List<File>): Int = try {
        unreferenced(rootfs, homes)
    } catch (e: IOException) {
        0
    }

    private fun unreferenced(rootfs: File, homes: List<File>): Int {
        val folder = folder(rootfs)
        val names = folder.list() ?: return 0
        val paths = setOf(folder.absolutePath, folder.canonicalPath)
        val used = HashSet<String>()
        var complete = true
        for (home in homes.filter { it.isDirectory }) {
            Files.walkFileTree(home.toPath(), object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (attrs.isSymbolicLink) {
                        val target = Files.readSymbolicLink(file).toString()
                        if (target.substringBeforeLast('/') in paths) used += target.substringAfterLast('/')
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                    complete = false
                    return FileVisitResult.TERMINATE
                }
            })
        }
        if (!complete) return 0
        return names.count { name ->
            name.startsWith(PREFIX) && name.removeSuffix(FILE_SUFFIX) !in used && File(folder, name).delete()
        }
    }
}
