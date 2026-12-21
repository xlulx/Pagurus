package io.github.xlulx.pagurus.storage

import io.github.xlulx.pagurus.runtime.LinuxFiles
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/**
 * The documents of a home folder. A document's id is its file's identity and guest path: grants are kept per id, and a
 * path alone would name whatever comes to be there later. An id works only while its file is at its path, and every
 * operation is on the file that was checked, open until this is closed.
 */
class HomeDocuments(
    rootfs: File,
    private val home: String,
    private val identify: (LinuxFiles.Entry) -> LinuxFiles.Identity? = LinuxFiles.Entry::identity,
) : AutoCloseable {
    data class Document(
        val id: String,
        val name: String,
        val isFolder: Boolean,
        val size: Long,
        val lastModified: Long,
    )

    private class Id(val identity: LinuxFiles.Identity, val path: String)

    private val tree = HomeTree(rootfs, home)

    /** Null when the home folder cannot be looked at. */
    val rootId: String? get() = tree.root?.let(::idOf)

    fun isRoot(id: String) = decode(id)?.path == home

    fun document(id: String): Document? = checked(id)?.let(::describe)

    fun children(id: String): List<Document> = tree.children(item(id), ::describe)

    /** What [id] names, open: its path may lead elsewhere by now. */
    fun open(id: String): LinuxFiles.Entry = item(id).shown

    fun isChild(parentId: String, id: String): Boolean {
        val parent = checked(parentId) ?: return false
        val child = checked(id) ?: return false
        return tree.isChild(parent.path, child.path)
    }

    fun create(parentId: String, name: String, directory: Boolean): String =
        tree.create(item(parentId), name, directory).let { idOf(it) ?: throw FileNotFoundException(it.path) }

    // With the identity of what was checked: whatever takes its place does not get the new id.
    fun rename(id: String, name: String): String = item(id).let { encode(identityOf(it), tree.rename(it, name)) }

    fun move(id: String, targetParentId: String): String =
        item(id).let { encode(identityOf(it), tree.move(it, item(targetParentId))) }

    fun delete(id: String) = tree.delete(item(id))

    /** The id of the folder holding [id]'s path now; null for the root or a folder that cannot be looked at. */
    fun parentOf(id: String): String? {
        val path = decode(id)?.path?.takeIf { it != home } ?: return null
        return find(path.substringBeforeLast('/'))?.let(::idOf)
    }

    override fun close() = tree.close()

    private fun describe(item: HomeTree.Item): Document? {
        val id = idOf(item) ?: return null
        return Document(id, item.name, item.shown.isFolder, item.shown.size, item.shown.lastModified)
    }

    private fun idOf(item: HomeTree.Item): String? = identify(item.shown)?.let { encode(it, item.path) }

    private fun identityOf(item: HomeTree.Item) = identify(item.shown) ?: throw FileNotFoundException(item.path)

    private fun find(path: String): HomeTree.Item? = try {
        tree.find(path)
    } catch (_: IOException) {
        null
    }

    private fun checked(id: String): HomeTree.Item? {
        val wanted = decode(id) ?: return null
        return find(wanted.path)?.takeIf { identify(it.shown) == wanted.identity }
    }

    private fun item(id: String): HomeTree.Item = checked(id) ?: throw FileNotFoundException(id)

    companion object {
        private val ID = Regex("""(\d{1,20})\.(\d{1,10}):(/.*)""", RegexOption.DOT_MATCHES_ALL)

        private fun encode(identity: LinuxFiles.Identity, path: String) =
            "${identity.inode.toULong()}.${identity.generation}:$path"

        /** Null for ids of the old, path only, form and for any spelling but the one [encode] gives. */
        private fun decode(id: String): Id? {
            val (inode, generation, path) = ID.matchEntire(id)?.destructured ?: return null
            val identity = LinuxFiles.Identity(
                inode.toULongOrNull()?.toLong() ?: return null,
                generation.toUIntOrNull()?.toLong() ?: return null,
            )
            return Id(identity, path).takeIf { encode(identity, path) == id }
        }
    }
}
