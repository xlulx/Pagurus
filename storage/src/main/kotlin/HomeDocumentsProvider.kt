package io.github.xlulx.pagurus.storage

import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import io.github.xlulx.pagurus.runtime.GuestUser
import io.github.xlulx.pagurus.runtime.LinuxEnvironment
import io.github.xlulx.pagurus.runtime.LinuxGate
import io.github.xlulx.pagurus.runtime.RootfsInstaller
import java.io.File
import java.io.FileNotFoundException

class HomeDocumentsProvider : DocumentsProvider() {
    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val cursor = MatrixCursor(projection ?: ROOT_COLUMNS)
        val context = requireContext()
        cursor.setNotificationUri(context.contentResolver, DocumentsContract.buildRootsUri(authority(context)))
        val installer = installer(context)
        // Shown again when the roots change after maintenance.
        val use = try {
            LinuxGate.shared.enter()
        } catch (e: LinuxGate.BusyException) {
            return cursor
        }
        use.use { addRoot(cursor, context, installer) }
        return cursor
    }

    private fun addRoot(cursor: MatrixCursor, context: Context, installer: RootfsInstaller) {
        if (installer.installed() == null) return
        val tree = tree(installer)
        cursor.newRow()
            .add(Root.COLUMN_ROOT_ID, ROOT_ID)
            .add(Root.COLUMN_DOCUMENT_ID, tree.home)
            .add(Root.COLUMN_TITLE, context.applicationInfo.loadLabel(context.packageManager).toString())
            .add(Root.COLUMN_SUMMARY, context.getString(R.string.documents_root_summary))
            .add(Root.COLUMN_ICON, context.applicationInfo.icon)
            .add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE or Root.FLAG_SUPPORTS_IS_CHILD or Root.FLAG_LOCAL_ONLY)
            .add(Root.COLUMN_AVAILABLE_BYTES, installer.rootfsDir.usableSpace)
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val cursor = MatrixCursor(projection ?: DOCUMENT_COLUMNS)
        inLinux { tree ->
            add(cursor, tree.entry(documentId) ?: throw FileNotFoundException(documentId), tree.home)
        }
        return cursor
    }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor {
        val cursor = MatrixCursor(projection ?: DOCUMENT_COLUMNS)
        inLinux { tree -> tree.children(parentDocumentId).forEach { add(cursor, it, tree.home) } }
        cursor.setNotificationUri(requireContext().contentResolver, childrenUri(parentDocumentId))
        return cursor
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        val use = enter()
        try {
            val file = tree().file(documentId)
            if (file.isDirectory) throw FileNotFoundException("$documentId is a folder")
            // In use until the other app closes it.
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode), closed) { use.close() }
        } catch (e: Throwable) {
            use.close()
            throw e
        }
    }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        val directory = mimeType == Document.MIME_TYPE_DIR
        val name = if (directory) displayName else withExtension(displayName, mimeType)
        return inLinux { it.create(parentDocumentId, name, directory) }.also { changed(parentDocumentId) }
    }

    override fun renameDocument(documentId: String, displayName: String): String =
        changing(documentId) { it.rename(documentId, displayName) }.also { changed(parentOf(documentId)) }

    override fun moveDocument(documentId: String, sourceParentDocumentId: String, targetParentDocumentId: String): String =
        changing(documentId) { it.move(documentId, targetParentDocumentId) }.also {
            changed(sourceParentDocumentId)
            changed(targetParentDocumentId)
        }

    override fun deleteDocument(documentId: String) {
        changing(documentId) { it.delete(documentId) }
        changed(parentOf(documentId))
    }

    /*
     * Documents are named by their paths, so a grant that outlives its document reaches whatever comes to be there
     * next. A change, finished or not, takes the grants of what it surely took away, looked at in the same use of
     * Linux: those of what was below it now, found among the persisted ones; a document's own after the call, as
     * Android first gives the caller a moved or renamed document with what the old one's grant allows. Until then that
     * document is being handed over, and no other change takes its grants.
     */
    private fun <T> changing(id: String, change: (HomeTree) -> T): T {
        val call = afterCall.get()
        if (call != null) handingOver.hold(id)
        var gone = false
        var goneBelow = emptyList<Uri>()
        try {
            return inLinux { tree ->
                val there = tree.has(id)
                val below = grantedBelow(persistedGrants(), authority(requireContext()), id)
                    .filter { (_, granted) -> tree.has(granted) }
                try {
                    change(tree)
                } finally {
                    gone = there && tree.lacks(id)
                    goneBelow = below.filter { (_, granted) -> !handingOver.holds(granted) && tree.lacks(granted) }
                        .map { (uri, _) -> uri }
                }
            }
        } finally {
            when {
                call == null -> if (gone) revokeOwn(id)
                gone -> call.add(id)
                else -> handingOver.release(id)
            }
            goneBelow.forEach(::revokeIfAble)
        }
    }

    private val afterCall = ThreadLocal<MutableList<String>>()
    private val handingOver = Holds()

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val gone = mutableListOf<String>()
        afterCall.set(gone)
        try {
            return super.call(method, arg, extras)
        } finally {
            afterCall.remove()
            for (id in gone) {
                revokeOwn(id)
                handingOver.release(id)
            }
        }
    }

    private class Holds {
        private val counts = HashMap<String, Int>()

        @Synchronized fun hold(id: String) {
            counts[id] = (counts[id] ?: 0) + 1
        }

        @Synchronized fun release(id: String) {
            val left = (counts[id] ?: return) - 1
            if (left == 0) counts.remove(id) else counts[id] = left
        }

        @Synchronized fun holds(id: String) = id in counts
    }

    private fun revokeOwn(id: String) {
        val authority = authority(requireContext())
        revokeIfAble(DocumentsContract.buildDocumentUri(authority, id))
        revokeIfAble(DocumentsContract.buildTreeDocumentUri(authority, id))
    }

    /** The change is done whatever this does, and the other grants still go. */
    private fun revokeIfAble(uri: Uri) {
        try {
            revoke(uri)
        } catch (_: RuntimeException) {
        }
    }

    internal var persistedGrants: () -> List<Uri> = {
        requireContext().contentResolver.outgoingPersistedUriPermissions.map { it.uri }
    }
    internal var revoke: (Uri) -> Unit = { requireContext().revokeUriPermission(it, ALL_ACCESS) }

    override fun removeDocument(documentId: String, parentDocumentId: String) = deleteDocument(documentId)

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean =
        inLinux { it.isChild(parentDocumentId, documentId) }

    private val closed by lazy { Handler(Looper.getMainLooper()) }

    /** Not while Linux files are replaced or removed. */
    private fun enter(): AutoCloseable = try {
        LinuxGate.shared.enter()
    } catch (e: LinuxGate.BusyException) {
        // The one failure other apps are told about.
        throw FileNotFoundException(e.message)
    }

    private fun <T> inLinux(block: (HomeTree) -> T): T = enter().use { block(tree()) }

    private fun add(cursor: MatrixCursor, entry: HomeTree.Entry, home: String) {
        val changeable = Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME or Document.FLAG_SUPPORTS_MOVE
        val flags = when {
            entry.id == home -> Document.FLAG_DIR_SUPPORTS_CREATE
            entry.isDirectory -> Document.FLAG_DIR_SUPPORTS_CREATE or changeable
            else -> Document.FLAG_SUPPORTS_WRITE or changeable
        }
        cursor.newRow()
            .add(Document.COLUMN_DOCUMENT_ID, entry.id)
            .add(Document.COLUMN_DISPLAY_NAME, entry.name)
            .add(Document.COLUMN_MIME_TYPE, if (entry.isDirectory) Document.MIME_TYPE_DIR else mimeType(entry.name))
            .add(Document.COLUMN_SIZE, if (entry.isDirectory) null else entry.size)
            .add(Document.COLUMN_LAST_MODIFIED, entry.lastModified)
            .add(Document.COLUMN_FLAGS, flags)
    }

    private fun tree(): HomeTree {
        val installer = installer(requireContext())
        if (installer.installed() == null) throw FileNotFoundException("Linux is not installed")
        return tree(installer)
    }

    private fun tree(installer: RootfsInstaller) =
        HomeTree(installer.rootfsDir, GuestUser.of(installer.rootfsDir).home)

    private fun changed(parentId: String) {
        requireContext().contentResolver.notifyChange(childrenUri(parentId), null)
    }

    private fun childrenUri(parentId: String): Uri =
        DocumentsContract.buildChildDocumentsUri(authority(requireContext()), parentId)

    private fun parentOf(id: String) = id.substringBeforeLast('/')

    companion object {
        private const val ROOT_ID = "home"

        private val ROOT_COLUMNS = arrayOf(
            Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_SUMMARY, Root.COLUMN_ICON,
            Root.COLUMN_FLAGS, Root.COLUMN_AVAILABLE_BYTES,
        )

        private val DOCUMENT_COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS,
        )

        fun authority(context: Context) = "${context.packageName}.documents"

        private const val ALL_ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

        /** Of [uris], those of [authority]'s documents or trees below [id], with the document each grants. */
        private fun grantedBelow(uris: List<Uri>, authority: String, id: String): List<Pair<Uri, String>> =
            uris.filter { it.authority == authority }.mapNotNull { uri ->
                val granted = runCatching {
                    if (DocumentsContract.isTreeUri(uri)) DocumentsContract.getTreeDocumentId(uri) else DocumentsContract.getDocumentId(uri)
                }.getOrNull()
                if (granted != null && granted.startsWith("$id/")) uri to granted else null
            }

        /** The file behind one of these documents, for maintenance, which the provider itself refuses; else null. */
        fun fileOf(context: Context, uri: Uri): File? {
            if (uri.authority != authority(context)) return null
            val id = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return null
            val installer = installer(context)
            if (installer.installed() == null) throw FileNotFoundException("Linux is not installed")
            return HomeTree(installer.rootfsDir, GuestUser.of(installer.rootfsDir).home).file(id)
        }

        fun rootsChanged(context: Context) {
            context.contentResolver.notifyChange(DocumentsContract.buildRootsUri(authority(context)), null)
        }

        private fun installer(context: Context) = RootfsInstaller(LinuxEnvironment.baseDir(context))

        private fun mimeType(name: String): String {
            val extension = name.substringAfterLast('.', "").lowercase()
            return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
        }

        /** Some apps give the type apart from a name without an extension. */
        private fun withExtension(name: String, mimeType: String): String {
            if (name.substringAfterLast('.', "").isNotEmpty()) return name
            val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType) ?: return name
            return "$name.$extension"
        }
    }
}
