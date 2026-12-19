package io.github.xlulx.pagurus.storage

import android.Manifest
import android.content.Context
import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.webkit.MimeTypeMap
import io.github.xlulx.pagurus.runtime.LinuxEnvironment
import io.github.xlulx.pagurus.runtime.LinuxGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
class HomeDocumentsProviderTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val provider by lazy {
        Robolectric.buildContentProvider(HomeDocumentsProvider::class.java)
            .create(
                ProviderInfo().apply {
                    authority = HomeDocumentsProvider.authority(context)
                    exported = true
                    grantUriPermissions = true
                    readPermission = Manifest.permission.MANAGE_DOCUMENTS
                    writePermission = Manifest.permission.MANAGE_DOCUMENTS
                },
            ).get()
            .apply { persistedGrants = { emptyList() } }
    }
    private val base by lazy { LinuxEnvironment.baseDir(context) }

    @After
    fun closeDocuments() {
        // Their uses end on the main thread, and the gate outlives each test.
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Before
    fun mimeTypes() {
        shadowOf(MimeTypeMap.getSingleton()).addExtensionMimeTypeMapping("txt", "text/plain")
    }

    private fun install(user: Boolean) {
        val rootfs = File(base, "rootfs")
        File(rootfs, "root").mkdirs()
        if (user) {
            File(rootfs, "home/pagurus").mkdirs()
            File(rootfs, "etc").mkdirs()
            File(rootfs, "etc/passwd").writeText("pagurus:x:1000:1000::/home/pagurus:/bin/bash\n")
            File(rootfs, "usr/bin").mkdirs()
            File(rootfs, "usr/bin/sudo").writeText("")
        }
        File(base, "rootfs.properties").writeText("version=4\nsha256=00\n")
    }

    @Test
    fun `no root until Linux is installed`() {
        assertEquals(0, provider.queryRoots(null).count)
    }

    @Test
    fun `the root is the user's home, or root's in older rootfs`() {
        install(user = false)
        provider.queryRoots(null).use {
            assertTrue(it.moveToFirst())
            assertEquals("/root", it.getString(it.getColumnIndexOrThrow(Root.COLUMN_DOCUMENT_ID)))
        }
        install(user = true)
        provider.queryRoots(null).use {
            assertTrue(it.moveToFirst())
            assertEquals("/home/pagurus", it.getString(it.getColumnIndexOrThrow(Root.COLUMN_DOCUMENT_ID)))
            assertEquals("Linux home", it.getString(it.getColumnIndexOrThrow(Root.COLUMN_SUMMARY)))
        }
    }

    @Test
    fun `creates, lists, writes and deletes documents`() {
        install(user = true)
        val folder = provider.createDocument("/home/pagurus", Document.MIME_TYPE_DIR, "src")
        val file = provider.createDocument(folder, "text/plain", "notes")
        val script = provider.createDocument(folder, "text/plain", "main.py")

        assertEquals("/home/pagurus/src/notes.txt", file)
        assertEquals("/home/pagurus/src/main.py", script)
        ParcelFileDescriptor.AutoCloseOutputStream(provider.openDocument(file, "w", null)).use {
            it.write("hello".toByteArray())
        }
        assertEquals("hello", File(base, "rootfs/home/pagurus/src/notes.txt").readText())

        provider.queryChildDocuments(folder, null, null as String?).use {
            assertEquals(2, it.count)
            it.moveToFirst()
            assertEquals("main.py", it.getString(it.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)))
            it.moveToNext()
            assertEquals(5L, it.getLong(it.getColumnIndexOrThrow(Document.COLUMN_SIZE)))
        }
        provider.queryDocument("/home/pagurus", null).use {
            it.moveToFirst()
            val flags = it.getInt(it.getColumnIndexOrThrow(Document.COLUMN_FLAGS))
            assertEquals(Document.FLAG_DIR_SUPPORTS_CREATE, flags)
            assertTrue(it.isNull(it.getColumnIndexOrThrow(Document.COLUMN_SIZE)))
        }

        provider.deleteDocument(file)
        assertFalse(File(base, "rootfs/home/pagurus/src/notes.txt").exists())
        assertTrue(provider.isChildDocument("/home/pagurus", script))
    }

    @Test
    fun `grants go with a document that moved or went away, and with what was below it`() {
        install(user = true)
        val authority = HomeDocumentsProvider.authority(context)
        fun document(id: String) = DocumentsContract.buildDocumentUri(authority, id)
        fun tree(id: String) = DocumentsContract.buildTreeDocumentUri(authority, id)
        fun folder(name: String) = provider.createDocument("/home/pagurus", Document.MIME_TYPE_DIR, name).also {
            provider.createDocument(it, "text/plain", "notes")
            provider.createDocument(it, Document.MIME_TYPE_DIR, "app")
        }
        val below = document("/home/pagurus/src/notes.txt")
        val treeBelow = tree("/home/pagurus/src/app")
        provider.persistedGrants = {
            listOf(
                below,
                treeBelow,
                document("/home/pagurus/srcs/notes.txt"),
                tree("/home/pagurus"),
                DocumentsContract.buildDocumentUri("other.documents", "/home/pagurus/src/notes.txt"),
            )
        }
        val revoked = mutableListOf<Uri>()
        provider.revoke = { revoked += it }
        val target = provider.createDocument("/home/pagurus", Document.MIME_TYPE_DIR, "old")
        folder("srcs")

        val renamed = folder("src")
        provider.renameDocument(renamed, "lib")
        assertEquals(listOf(document(renamed), tree(renamed), below, treeBelow), revoked)

        revoked.clear()
        val moved = folder("src")
        provider.moveDocument(moved, "/home/pagurus", target)
        assertEquals(listOf(document(moved), tree(moved), below, treeBelow), revoked)

        revoked.clear()
        val movedByOthers = folder("src")
        val elsewhere = provider.createDocument("/home/pagurus", Document.MIME_TYPE_DIR, "new")
        // As other apps move it: Android gives the caller the moved document from the old one's grant after
        // moveDocument returns, so that grant goes only after the call. A rename goes the same way.
        provider.call(
            "android:moveDocument",
            null,
            Bundle().apply {
                putParcelable("uri", document(movedByOthers))
                putParcelable("parentUri", document("/home/pagurus"))
                putParcelable("android.content.extra.TARGET_URI", document(elsewhere))
            },
        )
        assertTrue(File(base, "rootfs/home/pagurus/new/src").isDirectory)
        assertEquals(listOf(below, treeBelow, document(movedByOthers), tree(movedByOthers)), revoked)

        revoked.clear()
        provider.deleteDocument(target)
        assertEquals(listOf(document(target), tree(target)), revoked)
    }

    @Test
    fun `grants go with what a change took away, finished or not, and only that`() {
        install(user = true)
        val authority = HomeDocumentsProvider.authority(context)
        fun document(id: String) = DocumentsContract.buildDocumentUri(authority, id)
        val folder = provider.createDocument("/home/pagurus", Document.MIME_TYPE_DIR, "src")
        val kept = provider.createDocument(folder, "text/plain", "notes")
        provider.createDocument("/home/pagurus", Document.MIME_TYPE_DIR, "taken")
        // A fake-root record that cannot go, once the folder has.
        File(base, "rootfs/home/pagurus/.proot-meta-file.src/stuck").apply { parentFile!!.mkdirs() }.writeText("")
        // Already gone before any change here.
        val missing = document("$folder/missing.txt")
        provider.persistedGrants = { listOf(document(kept), missing) }
        val revoked = mutableListOf<Uri>()
        provider.revoke = { revoked += it }

        assertThrows(FileAlreadyExistsException::class.java) { provider.renameDocument(folder, "taken") }
        assertEquals(emptyList<Uri>(), revoked)

        assertThrows(IOException::class.java) { provider.deleteDocument(folder) }
        assertFalse(File(base, "rootfs/home/pagurus/src").exists())
        assertEquals(listOf(document(folder), DocumentsContract.buildTreeDocumentUri(authority, folder), document(kept)), revoked)
    }

    @Test
    fun `a grant that will not go stops neither the change nor the other grants`() {
        install(user = true)
        val authority = HomeDocumentsProvider.authority(context)
        val folder = provider.createDocument("/home/pagurus", Document.MIME_TYPE_DIR, "src")
        val kept = provider.createDocument(folder, "text/plain", "notes")
        provider.persistedGrants = { listOf(DocumentsContract.buildDocumentUri(authority, kept)) }
        val revoked = mutableListOf<Uri>()
        provider.revoke = {
            revoked += it
            throw SecurityException("no")
        }

        provider.deleteDocument(folder)

        assertFalse(File(base, "rootfs/home/pagurus/src").exists())
        assertEquals(3, revoked.size)
    }

    @Test
    fun `a change waits for one that another app's call is still handing over`() {
        install(user = true)
        val authority = HomeDocumentsProvider.authority(context)
        fun document(id: String) = DocumentsContract.buildDocumentUri(authority, id)
        val moved = provider.createDocument("/home/pagurus", Document.MIME_TYPE_DIR, "src")
        val target = provider.createDocument("/home/pagurus", Document.MIME_TYPE_DIR, "new")
        val other = provider.createDocument("/home/pagurus", Document.MIME_TYPE_DIR, "other")
        val handingOver = CountDownLatch(1)
        val handedOver = CountDownLatch(1)
        val revoked = Collections.synchronizedList(mutableListOf<Uri>())
        provider.revoke = {
            if (it == document(moved)) {
                handingOver.countDown()
                handedOver.await()
            }
            revoked += it
        }
        val first = thread {
            provider.call(
                "android:moveDocument",
                null,
                Bundle().apply {
                    putParcelable("uri", document(moved))
                    putParcelable("parentUri", document("/home/pagurus"))
                    putParcelable("android.content.extra.TARGET_URI", document(target))
                },
            )
        }
        handingOver.await()
        val second = thread { provider.deleteDocument(other) }

        second.join(300)
        assertTrue(second.isAlive)
        assertTrue(File(base, "rootfs/home/pagurus/other").exists())
        handedOver.countDown()
        first.join()
        second.join()

        assertFalse(File(base, "rootfs/home/pagurus/other").exists())
        assertEquals(document(moved), revoked.first())
        assertEquals(document(other), revoked[2])
    }

    @Test
    fun `grants go even when Linux files start being replaced during the change`() {
        install(user = true)
        val authority = HomeDocumentsProvider.authority(context)
        val folder = provider.createDocument("/home/pagurus", Document.MIME_TYPE_DIR, "src")
        val kept = provider.createDocument(folder, "text/plain", "notes")
        var maintenance: LinuxGate.Maintenance? = null
        var waiting: Thread? = null
        provider.persistedGrants = {
            // Closes the gate while the change holds it; the maintenance waits for the change to end.
            waiting = thread { maintenance = LinuxGate.shared.maintain(timeoutMs = 10_000) }
            while (!LinuxGate.shared.busy) Thread.sleep(1)
            listOf(DocumentsContract.buildDocumentUri(authority, kept))
        }
        val revoked = mutableListOf<Uri>()
        provider.revoke = { revoked += it }

        try {
            provider.deleteDocument(folder)
        } finally {
            waiting?.join()
            maintenance?.close()
        }
        assertEquals(3, revoked.size)
    }

    @Test
    fun `while Linux files are replaced, other apps see no home and change nothing`() {
        install(user = true)
        val maintenance = LinuxGate.shared.maintain()
        try {
            assertEquals(0, provider.queryRoots(null).count)
            assertThrows(FileNotFoundException::class.java) { provider.queryChildDocuments("/home/pagurus", null, null as String?) }
            assertThrows(FileNotFoundException::class.java) { provider.createDocument("/home/pagurus", "text/plain", "notes") }
            assertThrows(FileNotFoundException::class.java) { provider.openDocument("/home/pagurus/x", "w", null) }
        } finally {
            maintenance.close()
        }
        assertFalse(File(base, "rootfs/home/pagurus/notes.txt").exists())
        assertEquals(1, provider.queryRoots(null).count)
    }

    @Test
    fun `an open document keeps Linux in use until it is closed`() {
        install(user = true)
        val file = provider.createDocument("/home/pagurus", "text/plain", "notes")
        val document = provider.openDocument(file, "w", null)
        assertThrows(IOException::class.java) { LinuxGate.shared.maintain(timeoutMs = 50) }
        document.close()
        shadowOf(Looper.getMainLooper()).idle()
        LinuxGate.shared.maintain(timeoutMs = 1_000).close()
    }

    @Test
    fun `maintenance reads a document as the file behind it, and only this provider's`() {
        install(user = true)
        val authority = HomeDocumentsProvider.authority(context)
        val own = DocumentsContract.buildDocumentUri(authority, "/home/pagurus/b.tar")
        assertEquals(File(base, "rootfs/home/pagurus/b.tar"), HomeDocumentsProvider.fileOf(context, own))
        assertNull(HomeDocumentsProvider.fileOf(context, DocumentsContract.buildDocumentUri("other", "/home/pagurus/b.tar")))
        assertNull(HomeDocumentsProvider.fileOf(context, DocumentsContract.buildRootsUri(authority)))
    }
}
