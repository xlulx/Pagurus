package io.github.xlulx.pagurus.storage

import io.github.xlulx.pagurus.runtime.HardLinks
import io.github.xlulx.pagurus.runtime.LinuxFiles
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.FileAlreadyExistsException

/**
 * The home folder of a rootfs, by guest path. An item stays the same file or folder, whatever its path leads to
 * meanwhile, until this is closed. proot's own files (link2symlink's and fake root's) are not shown.
 */
class HomeTree(rootfs: File, private val home: String) : AutoCloseable {
    /** [entry] is what is at [path] itself; [shown] is what it leads to when it is a link. */
    class Item internal constructor(val path: String, internal val entry: LinuxFiles.Entry, val shown: LinuxFiles.Entry) {
        val name get() = path.substringAfterLast('/')
    }

    private val linux = LinuxFiles(rootfs)

    /** For tests: runs once a move has been checked. */
    internal var beforeMove: () -> Unit = {}

    /** Null when it is missing, or not a place for a home folder. */
    val root: Item? by lazy {
        val folder = linux.find(home)?.takeIf { it.isFolder }
        val places = generateSequence(folder) { it.above }.map { it.name }.toList().dropLast(1)
        folder?.takeIf { places.isNotEmpty() && places.last() != HardLinks.FOLDER }?.let { Item(home, it, it) }
    }

    fun find(path: String): Item? {
        val home = root ?: return null
        val names = names(path) ?: return null
        if (names.isEmpty()) return home
        val folder = linux.find(names.dropLast(1).joinToString("/"), home.entry) ?: return null
        return item(folder, path, names.last())
    }

    private fun item(folder: LinuxFiles.Entry, path: String, name: String): Item? {
        val entry = linux.child(folder, name) ?: return null
        return Item(path, entry, if (entry.isLink) linux.find(name, folder) ?: return null else entry)
    }

    /** What [read] makes of each item in [folder]; it is open only for that. Items it gives null for are left out. */
    fun <T : Any> children(folder: Item, read: (Item) -> T?): List<T> {
        checkFolder(folder)
        return folder.shown.names().filter { !isHidden(it) }.sorted().mapNotNull { name ->
            linux.scoped {
                try {
                    item(folder.shown, "${folder.path}/$name", name)?.let(read)
                } catch (_: IOException) {
                    null
                }
            }
        }
    }

    fun isChild(parentPath: String, path: String): Boolean =
        names(parentPath) != null && names(path) != null && path.startsWith("$parentPath/")

    fun create(folder: Item, name: String, directory: Boolean): Item {
        checkName(name)
        checkFolder(folder)
        for (free in freeNames(name, directory)) {
            val entry = try {
                if (directory) linux.createFolder(folder.shown, free, FOLDER_MODE) else linux.createFile(folder.shown, free, FILE_MODE)
            } catch (_: FileAlreadyExistsException) {
                continue
            }
            return Item("${folder.path}/$free", entry, entry)
        }
        throw IOException("no free name for $name")
    }

    /** The path [item] has now. */
    fun rename(item: Item, name: String): String {
        checkName(name)
        return moveTo(item, folderOf(item), item.path.substringBeforeLast('/'), name)
    }

    fun move(item: Item, target: Item): String {
        checkFolder(target)
        folderOf(item)
        return moveTo(item, target.shown, target.path, item.name)
    }

    fun delete(item: Item) {
        val folder = folderOf(item)
        // Only what is below the home folder itself, not what a link in it leads to.
        var direct: LinuxFiles.Entry? = root?.entry
        for (name in names(item.path).orEmpty().dropLast(1)) direct = direct?.let { linux.child(it, name) }
        if (direct?.isSame(folder) != true) throw FileNotFoundException(item.path)
        try {
            linux.child(folder, recordOf(item.name))?.let(::checkRemovable)
            linux.delete(item.entry)
            linux.child(folder, recordOf(item.name))?.let(::deleteRecord)
        } catch (e: AccessDeniedException) {
            throw FileNotFoundException("Permission denied for ${e.file}. Some entries may have been deleted.").also {
                it.initCause(e)
            }
        }
    }

    override fun close() = linux.close()

    private fun moveTo(item: Item, folder: LinuxFiles.Entry, folderPath: String, name: String): String {
        if (item.entry.isLink) {
            // Not through itself either, as it is not there after the move.
            val shown = linux.find(linux.target(item.entry), folder, without = item.entry)
            if (shown?.isSame(item.shown) != true) throw IOException("${item.name} would show another file in $folderPath")
        }
        // Refused before anything changes when the record could not follow. None can be at a name too long for one.
        // Only the record there now is the entry's: one that comes at the old name later is another entry's.
        val record = linux.child(folderOf(item), recordOf(item.name))
        if (record != null && recordOf(name).toByteArray().size > MAX_NAME_BYTES) {
            throw IOException("$name is too long to keep the owner and mode of ${item.name}")
        }
        linux.child(folder, recordOf(name))?.let { if (it.isFolder) throw inTheWay(it) }
        beforeMove()
        linux.move(item.entry, folder, name)
        // The name is the entry's now, and so is the record at it: one left by something gone is replaced or goes.
        try {
            if (record != null) {
                linux.move(record, folder, recordOf(name), replace = true)
            } else {
                linux.child(folder, recordOf(name))?.let(::deleteRecord)
            }
        } catch (e: IOException) {
            throw IOException("$name moved, but its owner and mode in Linux did not follow", e)
        }
        return "$folderPath/$name"
    }

    private fun deleteRecord(record: LinuxFiles.Entry) {
        checkRemovable(record)
        linux.delete(record)
    }

    /** proot makes no folders at these names: one with something in it is not ours to delete. */
    private fun checkRemovable(record: LinuxFiles.Entry) {
        if (record.isFolder && !record.isEmpty()) throw inTheWay(record)
    }

    private fun inTheWay(record: LinuxFiles.Entry) = IOException("${record.name} is in the way")

    private fun folderOf(item: Item): LinuxFiles.Entry =
        item.entry.above?.takeIf { item.path != home } ?: throw FileNotFoundException("${item.path} cannot be changed")

    private fun checkFolder(item: Item) {
        if (!item.shown.isFolder) throw FileNotFoundException("${item.path} is not a folder")
    }

    private fun names(path: String): List<String>? {
        if (path == home) return emptyList()
        if (!path.startsWith("$home/")) return null
        return path.removePrefix("$home/").split('/').takeIf { it.all(::validName) }
    }

    private fun freeNames(name: String, directory: Boolean): Sequence<String> {
        val dot = name.lastIndexOf('.')
        val (base, extension) = if (!directory && dot > 0) name.substring(0, dot) to name.substring(dot) else name to ""
        return sequenceOf(name) + (1..MAX_COPIES).asSequence().map { "$base ($it)$extension" }
    }

    private fun checkName(name: String) {
        require(validName(name)) { "invalid name: $name" }
    }

    private fun validName(name: String): Boolean =
        name.isNotEmpty() && name != "." && name != ".." && '/' !in name && '\u0000' !in name &&
            name.toByteArray().size <= MAX_NAME_BYTES && !isHidden(name)

    private fun recordOf(name: String) = RECORD_PREFIX + name

    companion object {
        private const val RECORD_PREFIX = ".proot-meta-file."
        private val HIDDEN_PREFIXES = listOf(".l2s.", ".proot.l2s.", RECORD_PREFIX)
        private const val MAX_COPIES = 999
        private const val MAX_NAME_BYTES = 255

        // The guest's umask is 022.
        private const val FILE_MODE = 0b110_100_100
        private const val FOLDER_MODE = 0b111_101_101

        fun isHidden(name: String) = HIDDEN_PREFIXES.any { name.startsWith(it) }
    }
}
