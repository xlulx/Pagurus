package io.github.xlulx.pagurus.storage

import io.github.xlulx.pagurus.runtime.FileTrees
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions

/**
 * An entry is named by its guest path. Links are resolved as the guest sees them, never by the host: one leading
 * outside [rootfs] would reach the app's private files. proot's own files (link2symlink's and fake root's) are not shown.
 */
class HomeTree(private val rootfs: File, val home: String) {
    data class Entry(
        val id: String,
        val name: String,
        val isDirectory: Boolean,
        val size: Long,
        val lastModified: Long,
    )

    fun entry(id: String): Entry? {
        val names = names(id) ?: return null
        val file = resolve(names, followLast = true) ?: return null
        if (!file.exists()) return null
        return Entry(id, names.lastOrNull() ?: home.substringAfterLast('/'), file.isDirectory, file.length(), file.lastModified())
    }

    fun children(id: String): List<Entry> {
        val dir = resolved(id)
        if (!dir.isDirectory) throw FileNotFoundException("$id is not a folder")
        return dir.list().orEmpty().filter { !isHidden(it) }.sorted().mapNotNull { entry("$id/$it") }
    }

    fun file(id: String): File = resolved(id)

    fun isChild(parentId: String, id: String): Boolean =
        names(parentId) != null && names(id) != null && id.startsWith("$parentId/")

    fun create(parentId: String, name: String, directory: Boolean): String {
        checkName(name)
        val dir = resolved(parentId)
        if (!dir.isDirectory) throw FileNotFoundException("$parentId is not a folder")
        val free = freeName(dir, name, directory)
        val path = File(dir, free).toPath()
        if (directory) Files.createDirectory(path) else Files.createFile(path)
        // Android gives app processes umask 077; the guest's is 022.
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(if (directory) "rwxr-xr-x" else "rw-r--r--"))
        return "$parentId/$free"
    }

    fun rename(id: String, name: String): String {
        checkName(name)
        val parentId = parentOf(id)
        return moveTo(id, parentId, name)
    }

    fun move(id: String, targetParentId: String): String = moveTo(id, targetParentId, id.substringAfterLast('/'))

    fun delete(id: String) {
        val names = names(id)
        if (names.isNullOrEmpty()) throw FileNotFoundException("$id cannot be changed")
        val deleted = try {
            FileTrees.withGuestHome(rootfs, home) { directory ->
                directory.withParent(names.joinToString("/")) { file ->
                    if (FileTrees.entryAttributes(file) == null) throw FileNotFoundException(id)
                    FileTrees.deleteUserEntry(file)
                    Files.deleteIfExists(metaFile(file).toPath())
                    true
                } == true
            }
        } catch (e: AccessDeniedException) {
            val name = File(e.file ?: names.last()).name
            throw FileNotFoundException("Permission denied for $name. Some entries may have been deleted.").also {
                it.initCause(e)
            }
        }
        if (deleted != true) throw FileNotFoundException(id)
    }

    private fun moveTo(id: String, targetParentId: String, name: String): String {
        val from = location(id)
        if (!exists(from)) throw FileNotFoundException(id)
        val targetNames = names(targetParentId) ?: throw FileNotFoundException(targetParentId)
        val dir = resolved(targetParentId)
        if (!dir.isDirectory) throw FileNotFoundException("$targetParentId is not a folder")
        val to = File(dir, name)
        if (exists(to)) throw FileAlreadyExistsException("$targetParentId/$name")
        if (Files.isSymbolicLink(from.toPath()) && shownAt(targetNames, from, to) != resolved(id)) {
            throw IOException("${from.name} would show another file in $targetParentId")
        }
        // Refused before anything changes when the record could not follow. None can be at a name too long for one.
        // Only the record there now is the entry's: one that comes at the old name later is another entry's.
        val meta = metaFile(from)
        val hasRecord = exists(meta)
        val record = metaFile(to)
        val recordFits = record.name.toByteArray().size <= MAX_NAME_BYTES
        if (hasRecord && !recordFits) {
            throw IOException("$name is too long to keep the owner and mode of ${from.name}")
        }
        if (Files.isDirectory(record.toPath(), LinkOption.NOFOLLOW_LINKS)) throw IOException("${record.name} is in the way")
        Files.move(from.toPath(), to.toPath())
        // The name is the entry's now, and so is the record at it: one left by something gone is replaced or goes.
        try {
            if (hasRecord) {
                Files.move(meta.toPath(), record.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } else if (recordFits) {
                Files.deleteIfExists(record.toPath())
            }
        } catch (e: IOException) {
            throw IOException("${to.name} moved, but its owner and mode in Linux did not follow", e)
        }
        return "$targetParentId/$name"
    }

    /**
     * What the link [link] would show as [to], in the folder named by [dirNames]; null when that goes through the link
     * at either place, as it is at neither before and after the move.
     */
    private fun shownAt(dirNames: List<String>, link: File, to: File): File? {
        val target = guestTarget(Files.readSymbolicLink(link.toPath()).toString())
        val avoid = setOf(link, to)
        if (target.startsWith("/")) return resolve(target.split('/'), followLast = true, from = emptyList(), avoid = avoid)
        return resolve(dirNames + target.split('/'), followLast = true, avoid = avoid)
    }

    private fun parentOf(id: String): String {
        if (names(id).isNullOrEmpty()) throw FileNotFoundException("$id cannot be changed")
        return id.substringBeforeLast('/')
    }

    private fun resolved(id: String): File {
        val names = names(id) ?: throw FileNotFoundException(id)
        return resolve(names, followLast = true) ?: throw FileNotFoundException(id)
    }

    private fun location(id: String): File {
        val names = names(id)
        if (names.isNullOrEmpty()) throw FileNotFoundException("$id cannot be changed")
        return resolve(names, followLast = false) ?: throw FileNotFoundException(id)
    }

    private fun names(id: String): List<String>? {
        if (id == home) return emptyList()
        if (!id.startsWith("$home/")) return null
        val names = id.removePrefix("$home/").split('/')
        return names.takeIf { it.all { name -> validName(name) } }
    }

    private fun resolve(
        names: List<String>,
        followLast: Boolean,
        from: List<String> = home.split('/'),
        avoid: Set<File> = emptySet(),
    ): File? {
        val pending = ArrayDeque(from + names)
        val done = ArrayList<String>()
        var links = 0
        while (pending.isNotEmpty()) {
            val name = pending.removeFirst()
            when (name) {
                "", "." -> continue
                ".." -> {
                    done.removeLastOrNull()
                    continue
                }
            }
            val host = File(rootfs, (done + name).joinToString("/"))
            if (host in avoid) return null
            // Links expand in front of the remaining names, so the last name is always [names]' own.
            if ((pending.isNotEmpty() || followLast) && Files.isSymbolicLink(host.toPath())) {
                if (++links > MAX_LINKS) return null
                val target = guestTarget(Files.readSymbolicLink(host.toPath()).toString())
                if (target.startsWith("/")) done.clear()
                target.split('/').asReversed().forEach { pending.addFirst(it) }
            } else {
                done += name
            }
        }
        return File(rootfs, done.joinToString("/"))
    }

    /** proot shows link targets as guest paths, but --link2symlink writes the host path. */
    private fun guestTarget(target: String): String {
        for (prefix in rootfsPaths) {
            if (target == prefix) return "/"
            if (target.startsWith("$prefix/")) return target.removePrefix(prefix)
        }
        return target
    }

    private val rootfsPaths: List<String> by lazy {
        listOf(rootfs.absolutePath, rootfs.canonicalPath).distinct()
    }

    private fun freeName(dir: File, name: String, directory: Boolean): String {
        if (!exists(File(dir, name))) return name
        val dot = name.lastIndexOf('.')
        val (base, extension) = if (!directory && dot > 0) name.substring(0, dot) to name.substring(dot) else name to ""
        for (n in 1..MAX_COPIES) {
            val candidate = "$base ($n)$extension"
            if (!exists(File(dir, candidate))) return candidate
        }
        throw IOException("no free name for $name")
    }

    private fun checkName(name: String) {
        require(validName(name)) { "invalid name: $name" }
    }

    private fun validName(name: String): Boolean =
        name.isNotEmpty() && name != "." && name != ".." && '/' !in name && '\u0000' !in name &&
            name.toByteArray().size <= MAX_NAME_BYTES && !isHidden(name)

    private fun metaFile(file: File) = File(file.parentFile, META_PREFIX + file.name)

    private fun exists(file: File) = Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)

    companion object {
        private const val META_PREFIX = ".proot-meta-file."
        private val HIDDEN_PREFIXES = listOf(".l2s.", ".proot.l2s.", META_PREFIX)
        private const val MAX_LINKS = 40
        private const val MAX_COPIES = 999
        private const val MAX_NAME_BYTES = 255

        fun isHidden(name: String) = HIDDEN_PREFIXES.any { name.startsWith(it) }
    }
}
