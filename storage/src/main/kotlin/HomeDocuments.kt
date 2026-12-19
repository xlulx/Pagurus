package io.github.xlulx.pagurus.storage

import io.github.xlulx.pagurus.runtime.FileIdentities
import io.github.xlulx.pagurus.runtime.FileIdentity
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/**
 * The documents of a [HomeTree]. A document's id is its file's identity and guest path: grants are kept per id, and a
 * path alone would name whatever comes to be there later. An id works only while its file is at its path.
 */
class HomeDocuments(private val tree: HomeTree, private val identities: FileIdentities) {
    private class Document(val identity: FileIdentity, val path: String)

    /** Null when the home folder cannot be looked at. */
    val rootId: String? get() = idOf(tree.home)

    fun isRoot(id: String) = decode(id)?.path == tree.home

    fun entry(id: String): HomeTree.Entry? = verified(id)?.let { tree.entry(it.path) }?.copy(id = id)

    fun children(id: String): List<HomeTree.Entry> =
        tree.children(pathOf(id)).mapNotNull { entry -> idOf(entry.id)?.let { entry.copy(id = it) } }

    fun file(id: String): File = tree.file(pathOf(id))

    /** Whether [fd] is open on [id]'s file, which may have changed since [file] found it. */
    fun opens(id: String, fd: Int): Boolean = decode(id)?.let { it.identity == identities.of(fd) } == true

    fun isChild(parentId: String, id: String): Boolean {
        val parent = verified(parentId) ?: return false
        val child = verified(id) ?: return false
        return tree.isChild(parent.path, child.path)
    }

    fun create(parentId: String, name: String, directory: Boolean): String {
        val path = tree.create(pathOf(parentId), name, directory)
        return idOf(path) ?: throw FileNotFoundException(path)
    }

    // The file it was checked to be: what may have taken its place meanwhile does not get the new id.
    fun rename(id: String, name: String): String = document(id).let { encode(it.identity, tree.rename(it.path, name)) }

    fun move(id: String, targetParentId: String): String =
        document(id).let { encode(it.identity, tree.move(it.path, pathOf(targetParentId))) }

    fun delete(id: String) = tree.delete(pathOf(id))

    /** The id of the folder holding [id]'s path now; null for the root or a folder that cannot be looked at. */
    fun parentOf(id: String): String? {
        val path = decode(id)?.path?.takeIf { it != tree.home } ?: return null
        return idOf(path.substringBeforeLast('/'))
    }

    private fun idOf(path: String): String? = identityAt(path)?.let { encode(it, path) }

    private fun identityAt(path: String): FileIdentity? = try {
        identities.of(tree.file(path))
    } catch (_: IOException) {
        null
    }

    private fun verified(id: String): Document? = decode(id)?.takeIf { identityAt(it.path) == it.identity }

    private fun document(id: String): Document = verified(id) ?: throw FileNotFoundException(id)

    private fun pathOf(id: String): String = document(id).path

    companion object {
        private val ID = Regex("""(\d{1,20})\.(\d{1,10}):(/.*)""", RegexOption.DOT_MATCHES_ALL)

        private fun encode(identity: FileIdentity, path: String) =
            "${identity.inode.toULong()}.${identity.generation}:$path"

        /** Null for ids of the old, path only, form and for any spelling but the one [encode] gives. */
        private fun decode(id: String): Document? {
            val (inode, generation, path) = ID.matchEntire(id)?.destructured ?: return null
            val identity = FileIdentity(
                inode.toULongOrNull()?.toLong() ?: return null,
                generation.toUIntOrNull()?.toLong() ?: return null,
            )
            return Document(identity, path).takeIf { encode(identity, path) == id }
        }
    }
}
