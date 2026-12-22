package io.github.xlulx.pagurus.runtime

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.AccessDeniedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.util.UUID

/**
 * The files of a rootfs, found as programs in Linux find them: a link leads where it leads there, never out of the
 * rootfs. What is found stays open until this is closed, so a path that changes meanwhile leads nothing elsewhere.
 * For one thread.
 */
class LinuxFiles(private val rootfs: File) : AutoCloseable {
    /** An inode is reused by later files; with its generation it names one file. */
    data class Identity(val inode: Long, val generation: Long)

    /** An open entry. [above] is the folder it is in; null for the rootfs itself. */
    class Entry internal constructor(internal val fd: Int, val above: Entry?, internal val rawName: ByteArray) {
        val name = rawName.decodeToString()

        private val status = LongArray(5).also { NativeFiles.checked(NativeFiles.status(fd, it), name) }
        private val type get() = status[0]

        val isFolder get() = type == FOLDER
        val isFile get() = type == FILE
        val isLink get() = type == LINK
        val size get() = status[3]
        val lastModified get() = status[4]

        /** Leads to what is open, wherever that is by now. Only until this is closed, and not for a link. */
        val file get() = File("/proc/self/fd/$fd")

        /** Null for what is neither a file nor a folder, or cannot be opened for reading. */
        fun identity(): Identity? = NativeFiles.generation(fd).takeIf { it >= 0 }?.let { Identity(status[2], it) }

        /** As `stat --format=%d:%i` writes it. */
        internal val deviceAndInode get() = "${status[1].toULong()}:${status[2].toULong()}"

        fun isSame(other: Entry) = status[1] == other.status[1] && status[2] == other.status[2]

        fun read(): InputStream {
            if (!isFile) throw IOException("$name is not a file")
            return FileInputStream(file)
        }

        /** Those that are UTF-8, as other names cannot be asked for. */
        fun names(): List<String> = rawNames().mapNotNull {
            it.decodeToString().takeIf { name -> name.toByteArray().contentEquals(it) }
        }

        fun isEmpty() = rawNames().isEmpty()

        internal fun rawNames(): List<ByteArray> {
            val all = NativeFiles.names(fd) ?: throw AccessDeniedException(name)
            val names = ArrayList<ByteArray>()
            var start = 0
            for (at in all.indices) {
                if (all[at] != 0.toByte()) continue
                names += all.copyOfRange(start, at)
                start = at + 1
            }
            return names
        }
    }

    private val open = ArrayList<Int>()

    val root: Entry

    init {
        NativeFiles.require()
        root = opened(NativeFiles.checked(NativeFiles.pin(-1, rootfs.path.toByteArray()), rootfs.name), null, ByteArray(0))
    }

    /**
     * [path] from [from], or from the rootfs when absolute. Null when nothing is there, or when the way leads through
     * [without].
     */
    fun find(path: String, from: Entry = root, followLast: Boolean = true, without: Entry? = null): Entry? {
        var at = if (path.startsWith("/")) root else from
        val pending = ArrayDeque(path.split('/'))
        var links = 0
        while (pending.isNotEmpty()) {
            val name = pending.removeFirst()
            // For "..", "." and a last "/" too.
            if (!at.isFolder) return null
            if (name.isEmpty() || name == ".") continue
            if (name == "..") {
                at = at.above ?: at
                continue
            }
            val next = child(at, name) ?: return null
            if (without != null && next.isSame(without)) return null
            // Links expand in front of the remaining names, so the last name is always [path]'s own.
            if (next.isLink && (pending.isNotEmpty() || followLast)) {
                if (++links > MAX_LINKS) return null
                val target = target(next)
                if (target.startsWith("/")) at = root
                target.split('/').asReversed().forEach(pending::addFirst)
            } else {
                at = next
            }
        }
        return at
    }

    /** The entry itself, a link too. */
    fun child(folder: Entry, name: String): Entry? {
        require('/' !in name && name != "." && name != "..") { name }
        return child(folder, name.toByteArray())
    }

    internal fun child(folder: Entry, name: ByteArray): Entry? {
        val fd = NativeFiles.pin(folder.fd, name)
        if (NativeFiles.isMissing(fd)) return null
        return opened(NativeFiles.checked(fd, name.decodeToString()), folder, name)
    }

    /** proot shows link targets as guest paths, but --link2symlink writes the host path. */
    fun target(link: Entry): String {
        val target = NativeFiles.readLink(link.fd)?.decodeToString() ?: throw IOException("${link.name} is not a link")
        for (prefix in rootfsPaths) {
            if (target == prefix) return "/"
            if (target.startsWith("$prefix/")) return target.removePrefix(prefix)
        }
        return target
    }

    /** Never over something that is there, nor through a link. */
    fun createFile(folder: Entry, name: String, mode: Int): Entry =
        opened(NativeFiles.checked(NativeFiles.createFile(folder.fd, name.toByteArray(), mode), name), folder, name.toByteArray())

    fun createFolder(folder: Entry, name: String, mode: Int): Entry =
        opened(NativeFiles.checked(NativeFiles.createFolder(folder.fd, name.toByteArray(), mode), name), folder, name.toByteArray())

    internal fun createLink(folder: Entry, name: String, target: ByteArray): Entry =
        opened(NativeFiles.checked(NativeFiles.createLink(folder.fd, name.toByteArray(), target), name), folder, name.toByteArray())

    /** The folder at [path], with those missing on the way made. */
    fun makeFolders(path: String, mode: Int, from: Entry = root): Entry {
        var at = if (path.startsWith("/")) root else from
        for (name in path.split('/')) {
            if (name.isEmpty()) continue
            val next = find(name, at) ?: try {
                createFolder(at, name, mode)
            } catch (e: FileAlreadyExistsException) {
                // Made by someone else since, or a link that leads nowhere.
                find(name, at) ?: throw e
            }
            if (!next.isFolder) throw IOException("$name is not a folder")
            at = next
        }
        return at
    }

    /** What is at [name] is replaced in one step, a link too: whoever reads it finds the old or the new, both whole. */
    fun write(folder: Entry, name: String, content: ByteArray, mode: Int) {
        val temporary = createFile(folder, freshName(), mode)
        try {
            temporary.file.writeBytes(content)
            move(temporary, folder, name, replace = true)
        } catch (e: IOException) {
            discard(temporary)
            throw e
        }
    }

    /** For what was made under a [freshName]. Opens nothing, as having too much open may be why it has to go. */
    internal fun discard(entry: Entry) {
        NativeFiles.remove(entry.above!!.fd, entry.rawName, entry.isFolder)
    }

    /** Nothing is moved when [entry] is no longer at its name. */
    fun move(entry: Entry, folder: Entry, name: String, replace: Boolean = false) =
        move(entry, folder, name.toByteArray(), replace)

    internal fun move(entry: Entry, folder: Entry, name: ByteArray, replace: Boolean = false) {
        val from = entry.above ?: throw IOException("the rootfs cannot be moved")
        checkInPlace(entry, from)
        val moved = NativeFiles.rename(from.fd, entry.rawName, folder.fd, name, replace)
        NativeFiles.checked(moved, name.decodeToString())
    }

    /** With everything in it. Nothing is deleted when [entry] is no longer at its name, or cannot go from there. */
    fun delete(entry: Entry) = delete(entry) {}

    /** [emptied] runs once nothing is left in a folder. */
    internal fun delete(entry: Entry, emptied: () -> Unit) {
        val folder = checkDeletable(entry)
        if (entry.isFolder) {
            for (name in entry.rawNames()) scoped { child(entry, name)?.let { delete(it) } }
            emptied()
            // Its name may be another folder's by now.
            checkInPlace(entry, folder)
        }
        NativeFiles.checked(NativeFiles.remove(folder.fd, entry.rawName, entry.isFolder), entry.name)
    }

    /** What [delete] checks first; for callers with more than one entry to delete. Returns the folder it is in. */
    fun checkDeletable(entry: Entry): Entry {
        val folder = entry.above ?: throw IOException("the rootfs cannot be deleted")
        if (!Files.isWritable(folder.file.toPath())) throw AccessDeniedException(entry.name)
        checkInPlace(entry, folder)
        return folder
    }

    /** Unlike [delete], fails when something is in it. */
    fun deleteEmptyFolder(entry: Entry) {
        val folder = entry.above ?: throw IOException("the rootfs cannot be deleted")
        checkInPlace(entry, folder)
        NativeFiles.checked(NativeFiles.remove(folder.fd, entry.rawName, true), entry.name)
    }

    internal fun checkInPlace(entry: Entry, folder: Entry) {
        val there = child(folder, entry.rawName)
        if (there?.isSame(entry) != true) throw IOException("${entry.name} is no longer what was at its name")
    }

    /** Closes what [block] found when it ends. */
    fun <T> scoped(block: () -> T): T {
        val before = open.size
        try {
            return block()
        } finally {
            closeFrom(before)
        }
    }

    override fun close() = closeFrom(0)

    private fun closeFrom(first: Int) {
        while (open.size > first) NativeFiles.close(open.removeAt(open.lastIndex))
    }

    private fun opened(fd: Int, above: Entry?, name: ByteArray): Entry {
        open += fd
        return Entry(fd, above, name)
    }

    internal val rootfsPaths: List<String> by lazy { listOf(rootfs.absolutePath, rootfs.canonicalPath).distinct() }

    companion object {
        private const val FOLDER = 0x4000L
        private const val FILE = 0x8000L
        private const val LINK = 0xA000L
        private const val MAX_LINKS = 40

        /** Not to be guessed, so nothing waits there. */
        internal fun freshName() = ".pagurus-${UUID.randomUUID()}"
    }
}
