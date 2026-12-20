package io.github.xlulx.pagurus.storage

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.system.ErrnoException
import android.system.Os
import android.webkit.MimeTypeMap
import io.github.xlulx.pagurus.runtime.FileIdentities
import io.github.xlulx.pagurus.runtime.GuestUser
import io.github.xlulx.pagurus.runtime.LinuxEnvironment
import io.github.xlulx.pagurus.runtime.LinuxGate
import io.github.xlulx.pagurus.runtime.NativeFileIdentities
import io.github.xlulx.pagurus.runtime.RootfsInstaller
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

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
        val id = documents(installer, identities).rootId ?: return
        cursor.newRow()
            .add(Root.COLUMN_ROOT_ID, ROOT_ID)
            .add(Root.COLUMN_DOCUMENT_ID, id)
            .add(Root.COLUMN_TITLE, context.applicationInfo.loadLabel(context.packageManager).toString())
            .add(Root.COLUMN_SUMMARY, context.getString(R.string.documents_root_summary))
            .add(Root.COLUMN_ICON, context.applicationInfo.icon)
            .add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE or Root.FLAG_SUPPORTS_IS_CHILD or Root.FLAG_LOCAL_ONLY)
            .add(Root.COLUMN_AVAILABLE_BYTES, installer.rootfsDir.usableSpace)
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val cursor = MatrixCursor(projection ?: DOCUMENT_COLUMNS)
        inLinux { documents ->
            add(cursor, documents.entry(documentId) ?: throw FileNotFoundException(documentId), documents)
        }
        return cursor
    }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor {
        val cursor = MatrixCursor(projection ?: DOCUMENT_COLUMNS)
        inLinux { documents -> documents.children(parentDocumentId).forEach { add(cursor, it, documents) } }
        cursor.setNotificationUri(requireContext().contentResolver, childrenUri(parentDocumentId))
        return cursor
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        val flags = ParcelFileDescriptor.parseMode(mode)
        val use = enter()
        val (documents, descriptor) = try {
            val documents = documents()
            val file = documents.file(documentId)
            if (file.isDirectory) throw FileNotFoundException("$documentId is a folder")
            // Only what is still the document is created or cut short. In use until the other app closes it.
            documents to ParcelFileDescriptor.open(file, flags and CHECKED_FIRST.inv(), closed) { use.close() }
        } catch (e: Throwable) {
            use.close()
            throw e
        }
        try {
            if (!documents.opens(documentId, descriptor.fd)) throw FileNotFoundException(documentId)
            if (flags and ParcelFileDescriptor.MODE_TRUNCATE != 0) truncate(descriptor)
            return descriptor
        } catch (e: Throwable) {
            descriptor.close()
            throw e
        }
    }

    private fun truncate(descriptor: ParcelFileDescriptor) {
        try {
            Os.ftruncate(descriptor.fileDescriptor, 0)
        } catch (e: ErrnoException) {
            throw IOException(e)
        }
    }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        val directory = mimeType == Document.MIME_TYPE_DIR
        val name = if (directory) displayName else withExtension(displayName, mimeType)
        return inLinux { it.create(parentDocumentId, name, directory) }.also { changed(parentDocumentId) }
    }

    // Folders are told of a change that failed too, as it may have changed them half way.

    override fun renameDocument(documentId: String, displayName: String): String = inLinux { documents ->
        val parent = documents.parentOf(documentId)
        try {
            documents.rename(documentId, displayName)
        } finally {
            changed(parent)
        }
    }

    override fun moveDocument(documentId: String, sourceParentDocumentId: String, targetParentDocumentId: String): String =
        inLinux { documents ->
            val source = documents.parentOf(documentId)
            try {
                documents.move(documentId, targetParentDocumentId)
            } finally {
                changed(source)
                changed(targetParentDocumentId)
            }
        }

    override fun deleteDocument(documentId: String) = inLinux { documents ->
        val parent = documents.parentOf(documentId)
        try {
            documents.delete(documentId)
        } finally {
            changed(parent)
        }
    }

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

    private fun <T> inLinux(block: (HomeDocuments) -> T): T = enter().use { block(documents()) }

    private fun add(cursor: MatrixCursor, entry: HomeTree.Entry, documents: HomeDocuments) {
        val changeable = Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME or Document.FLAG_SUPPORTS_MOVE
        val flags = when {
            documents.isRoot(entry.id) -> Document.FLAG_DIR_SUPPORTS_CREATE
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

    internal var identities: FileIdentities = NativeFileIdentities

    private fun documents(): HomeDocuments {
        val installer = installer(requireContext())
        if (installer.installed() == null) throw FileNotFoundException("Linux is not installed")
        return documents(installer, identities)
    }

    private fun changed(parentId: String?) {
        if (parentId != null) requireContext().contentResolver.notifyChange(childrenUri(parentId), null)
    }

    private fun childrenUri(parentId: String): Uri =
        DocumentsContract.buildChildDocumentsUri(authority(requireContext()), parentId)

    companion object {
        private const val ROOT_ID = "home"

        private const val CHECKED_FIRST = ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE

        private val ROOT_COLUMNS = arrayOf(
            Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_SUMMARY, Root.COLUMN_ICON,
            Root.COLUMN_FLAGS, Root.COLUMN_AVAILABLE_BYTES,
        )

        private val DOCUMENT_COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS,
        )

        fun authority(context: Context) = "${context.packageName}.documents"

        /** The file behind one of these documents, for maintenance, which the provider itself refuses; else null. */
        fun fileOf(context: Context, uri: Uri, identities: FileIdentities = NativeFileIdentities): File? {
            if (uri.authority != authority(context)) return null
            val id = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return null
            val installer = installer(context)
            if (installer.installed() == null) throw FileNotFoundException("Linux is not installed")
            return documents(installer, identities).file(id)
        }

        private fun documents(installer: RootfsInstaller, identities: FileIdentities) =
            HomeDocuments(HomeTree(installer.rootfsDir, GuestUser.of(installer.rootfsDir).home), identities)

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
