package io.github.xlulx.pagurus.storage

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import io.github.xlulx.pagurus.runtime.GuestUser
import io.github.xlulx.pagurus.runtime.LinuxEnvironment
import io.github.xlulx.pagurus.runtime.RootfsInstaller
import java.io.FileNotFoundException

/** The Linux home folder in Android's file manager and in other apps' file pickers. Absent until Linux is installed. */
class HomeDocumentsProvider : DocumentsProvider() {
    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val cursor = MatrixCursor(projection ?: ROOT_COLUMNS)
        val context = requireContext()
        cursor.setNotificationUri(context.contentResolver, DocumentsContract.buildRootsUri(authority(context)))
        val installer = installer(context)
        if (installer.installed() == null) return cursor
        val tree = tree(installer)
        cursor.newRow()
            .add(Root.COLUMN_ROOT_ID, ROOT_ID)
            .add(Root.COLUMN_DOCUMENT_ID, tree.home)
            .add(Root.COLUMN_TITLE, context.applicationInfo.loadLabel(context.packageManager).toString())
            .add(Root.COLUMN_SUMMARY, context.getString(R.string.documents_root_summary))
            .add(Root.COLUMN_ICON, context.applicationInfo.icon)
            .add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE or Root.FLAG_SUPPORTS_IS_CHILD or Root.FLAG_LOCAL_ONLY)
            .add(Root.COLUMN_AVAILABLE_BYTES, installer.rootfsDir.usableSpace)
        return cursor
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val cursor = MatrixCursor(projection ?: DOCUMENT_COLUMNS)
        val tree = tree()
        add(cursor, tree.entry(documentId) ?: throw FileNotFoundException(documentId), tree.home)
        return cursor
    }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor {
        val cursor = MatrixCursor(projection ?: DOCUMENT_COLUMNS)
        val tree = tree()
        tree.children(parentDocumentId).forEach { add(cursor, it, tree.home) }
        cursor.setNotificationUri(requireContext().contentResolver, childrenUri(parentDocumentId))
        return cursor
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        val file = tree().file(documentId)
        if (file.isDirectory) throw FileNotFoundException("$documentId is a folder")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
    }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        val directory = mimeType == Document.MIME_TYPE_DIR
        val name = if (directory) displayName else withExtension(displayName, mimeType)
        return tree().create(parentDocumentId, name, directory).also { changed(parentDocumentId) }
    }

    override fun renameDocument(documentId: String, displayName: String): String =
        tree().rename(documentId, displayName).also { changed(parentOf(documentId)) }

    override fun moveDocument(documentId: String, sourceParentDocumentId: String, targetParentDocumentId: String): String =
        tree().move(documentId, targetParentDocumentId).also {
            changed(sourceParentDocumentId)
            changed(targetParentDocumentId)
        }

    override fun deleteDocument(documentId: String) {
        tree().delete(documentId)
        changed(parentOf(documentId))
    }

    override fun removeDocument(documentId: String, parentDocumentId: String) = deleteDocument(documentId)

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean =
        tree().isChild(parentDocumentId, documentId)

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

        /** Linux was installed, replaced or removed: file managers show or hide the folder. */
        fun rootsChanged(context: Context) {
            context.contentResolver.notifyChange(DocumentsContract.buildRootsUri(authority(context)), null)
        }

        private fun installer(context: Context) = RootfsInstaller(LinuxEnvironment.baseDir(context))

        private fun mimeType(name: String): String {
            val extension = name.substringAfterLast('.', "").lowercase()
            return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
        }

        /** Some apps give the type apart from a name without an extension; a name with one stays (main.py). */
        private fun withExtension(name: String, mimeType: String): String {
            if (name.substringAfterLast('.', "").isNotEmpty()) return name
            val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType) ?: return name
            return "$name.$extension"
        }
    }
}
