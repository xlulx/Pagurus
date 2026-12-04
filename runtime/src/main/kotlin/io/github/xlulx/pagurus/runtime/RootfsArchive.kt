package io.github.xlulx.pagurus.runtime

import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption

/** Unpacks a rootfs `.tar.xz` (as rootfs/build.sh writes it) into a directory. */
object RootfsArchive {
    /** What [extract] did. [skipped] lists entries it refused or could not create, with why. */
    data class Result(val entries: Int, val skipped: List<String>)

    fun interface Progress {
        fun onEntries(count: Int)
    }

    /** Sets a file's mode with its set-user-ID and set-group-ID bits, which Java's file API cannot. */
    fun interface Chmod {
        fun chmod(path: String, mode: Int)
    }

    private val ANDROID_CHMOD = Chmod { path, mode -> android.system.Os.chmod(path, mode) }

    /** S_ISUID and S_ISGID. */
    private const val SET_ID_BITS = 0b110_000_000_000
    private const val MODE_BITS = 0b111_111_111_111

    /**
     * Unpacks the xz-compressed tar [archive] into [destination], which should be
     * empty or missing.
     *
     * - Entries that would land outside [destination] (`../`, absolute paths) are skipped.
     * - Symlinks are created last, so no entry is ever written through one.
     *   Their targets are kept as they are: they are resolved inside the guest.
     * - Hard links are copies when the file system refuses them (Android often does).
     * - Executable bits are kept, and set-user-ID and set-group-ID bits through [chmod] (proot's fake root honours
     *   them, e.g. for sudo); other mode bits and owners are not (proot fakes them).
 * - Names are UTF-8, as in Debian (e.g. ca-certificates has non-ASCII file names).
     */
    fun extract(archive: InputStream, destination: File, progress: Progress? = null, chmod: Chmod = ANDROID_CHMOD): Result {
        val root = destination.toPath().toAbsolutePath().normalize()
        Files.createDirectories(root)
        val symlinks = LinkedHashMap<Path, String>()
        val skipped = mutableListOf<String>()
        var entries = 0

        TarArchiveInputStream(XZCompressorInputStream(archive.buffered(1 shl 16)), "UTF-8").use { tar ->
            while (true) {
                val entry = tar.nextEntry ?: break
                val target = inside(root, entry.name)
                if (target == null) {
                    skipped += "${entry.name}: outside the rootfs"
                    continue
                }
                when {
                    entry.isDirectory -> Files.createDirectories(target)
                    entry.isSymbolicLink -> {
                        Files.createDirectories(target.parent)
                        symlinks.remove(target)
                        symlinks[target] = entry.linkName
                    }
                    entry.isLink -> {
                        val source = inside(root, entry.linkName)
                        if (source == null || !Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) {
                            skipped += "${entry.name}: hard link to missing ${entry.linkName}"
                            continue
                        }
                        Files.createDirectories(target.parent)
                        symlinks.remove(target)
                        Files.deleteIfExists(target)
                        try {
                            Files.createLink(target, source)
                        } catch (e: IOException) {
                            Files.copy(source, target, StandardCopyOption.COPY_ATTRIBUTES)
                        } catch (e: UnsupportedOperationException) {
                            Files.copy(source, target, StandardCopyOption.COPY_ATTRIBUTES)
                        }
                    }
                    entry.isFile -> {
                        Files.createDirectories(target.parent)
                        symlinks.remove(target)
                        Files.copy(tar, target, StandardCopyOption.REPLACE_EXISTING)
                        val file = target.toFile()
                        file.setReadable(true, false)
                        if (entry.mode and 0b001_001_001 != 0) file.setExecutable(true, false)
                        if (entry.mode and SET_ID_BITS != 0) {
                            try {
                                chmod.chmod(target.toString(), entry.mode and MODE_BITS)
                            } catch (e: Exception) {
                                skipped += "${entry.name}: set-ID bits not kept: $e"
                            }
                        }
                    }
                    else -> {
                        // Device nodes and FIFOs: proot provides /dev, nothing to create.
                        continue
                    }
                }
                entries++
                if (entries % 1000 == 0) progress?.onEntries(entries)
            }
        }

        for ((link, linkTarget) in symlinks) {
            try {
                Files.deleteIfExists(link)
                Files.createSymbolicLink(link, Paths.get(linkTarget))
            } catch (e: IOException) {
                skipped += "${root.relativize(link)}: symlink to $linkTarget failed: $e"
            }
        }
        progress?.onEntries(entries)
        return Result(entries, skipped)
    }

    /** [name] resolved under [root], or null when it would leave it. */
    internal fun inside(root: Path, name: String): Path? {
        val relative = name.trimStart('/').removePrefix("./").trimEnd('/')
        if (relative.isEmpty() || relative == ".") return null
        val resolved = root.resolve(relative).normalize()
        return if (resolved.startsWith(root) && resolved != root) resolved else null
    }
}
