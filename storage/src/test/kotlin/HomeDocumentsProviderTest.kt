package io.github.xlulx.pagurus.storage

import android.Manifest
import android.content.Context
import android.content.pm.ProviderInfo
import android.net.Uri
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
import java.nio.file.Files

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
            .apply { identify = this@HomeDocumentsProviderTest.identities }
    }
    private val identities = FakeIdentities()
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

    private fun rootId(): String = provider.queryRoots(null).use {
        assertTrue(it.moveToFirst())
        it.getString(it.getColumnIndexOrThrow(Root.COLUMN_DOCUMENT_ID))
    }

    private fun inode(path: String) = Files.getAttribute(File(base, "rootfs$path").toPath(), "unix:ino") as Long

    @Test
    fun `no root until Linux is installed`() {
        assertEquals(0, provider.queryRoots(null).count)
    }

    @Test
    fun `the root is the user's home, or root's in older rootfs`() {
        install(user = false)
        assertEquals("${inode("/root")}.0:/root", rootId())
        install(user = true)
        assertEquals("${inode("/home/pagurus")}.0:/home/pagurus", rootId())
        provider.queryRoots(null).use {
            assertTrue(it.moveToFirst())
            assertEquals("Linux home", it.getString(it.getColumnIndexOrThrow(Root.COLUMN_SUMMARY)))
        }
    }

    @Test
    fun `creates, lists, writes and deletes documents`() {
        install(user = true)
        val home = rootId()
        val folder = provider.createDocument(home, Document.MIME_TYPE_DIR, "src")
        val file = provider.createDocument(folder, "text/plain", "notes")
        val script = provider.createDocument(folder, "text/plain", "main.py")

        assertEquals("${inode("/home/pagurus/src/notes.txt")}.0:/home/pagurus/src/notes.txt", file)
        assertEquals("${inode("/home/pagurus/src/main.py")}.0:/home/pagurus/src/main.py", script)
        ParcelFileDescriptor.AutoCloseOutputStream(provider.openDocument(file, "w", null)).use {
            it.write("hello".toByteArray())
        }
        assertEquals("hello", File(base, "rootfs/home/pagurus/src/notes.txt").readText())

        provider.queryChildDocuments(folder, null, null as String?).use {
            assertEquals(2, it.count)
            it.moveToFirst()
            assertEquals("main.py", it.getString(it.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)))
            assertEquals(script, it.getString(it.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)))
            it.moveToNext()
            assertEquals(5L, it.getLong(it.getColumnIndexOrThrow(Document.COLUMN_SIZE)))
        }
        provider.queryDocument(home, null).use {
            it.moveToFirst()
            val flags = it.getInt(it.getColumnIndexOrThrow(Document.COLUMN_FLAGS))
            assertEquals(Document.FLAG_DIR_SUPPORTS_CREATE, flags)
            assertTrue(it.isNull(it.getColumnIndexOrThrow(Document.COLUMN_SIZE)))
        }

        provider.deleteDocument(file)
        assertFalse(File(base, "rootfs/home/pagurus/src/notes.txt").exists())
        assertTrue(provider.isChildDocument(home, script))
    }

    @Test
    fun `a folder is told of a change that failed half way`() {
        install(user = true)
        val home = rootId()
        val folder = provider.createDocument(home, Document.MIME_TYPE_DIR, "src")
        // A fake-root record that cannot go, once the folder has.
        File(base, "rootfs/home/pagurus/.proot-meta-file.src/stuck").apply { parentFile!!.mkdirs() }.writeText("")
        val resolver = shadowOf(context.contentResolver)
        resolver.notifiedUris.clear()

        assertThrows(IOException::class.java) { provider.deleteDocument(folder) }

        assertFalse(File(base, "rootfs/home/pagurus/src").exists())
        val children = DocumentsContract.buildChildDocumentsUri(HomeDocumentsProvider.authority(context), home)
        assertEquals(listOf(children), resolver.notifiedUris.map { it.uri })
    }

    @Test
    fun `documents named by path alone, as before, are not found`() {
        install(user = true)
        File(base, "rootfs/home/pagurus/notes.txt").writeText("hello")

        assertThrows(FileNotFoundException::class.java) { provider.queryDocument("/home/pagurus/notes.txt", null) }
        assertThrows(FileNotFoundException::class.java) { provider.openDocument("/home/pagurus/notes.txt", "r", null) }
        assertThrows(FileNotFoundException::class.java) { provider.deleteDocument("/home/pagurus/notes.txt") }
        assertFalse(provider.isChildDocument("/home/pagurus", "/home/pagurus/notes.txt"))
        assertEquals("hello", File(base, "rootfs/home/pagurus/notes.txt").readText())
    }

    @Test
    fun `a document opened for writing is the file that was checked, not one that takes its place`() {
        install(user = true)
        val file = provider.createDocument(rootId(), "text/plain", "notes")
        val host = File(base, "rootfs/home/pagurus/notes.txt").apply { writeText("hello") }
        val old = File(host.parentFile, "old.txt")
        identities.afterLookup = {
            host.renameTo(old)
            host.writeText("other")
        }

        ParcelFileDescriptor.AutoCloseOutputStream(provider.openDocument(file, "wt", null)).use { it.write("H".toByteArray()) }

        assertEquals("H", old.readText())
        assertEquals("other", host.readText())
        assertThrows(FileNotFoundException::class.java) { provider.openDocument(file, "wt", null) }
        assertEquals("other", host.readText())
    }

    @Test
    fun `writing without cutting short keeps the rest of the document`() {
        install(user = true)
        val file = provider.createDocument(rootId(), "text/plain", "notes")
        val host = File(base, "rootfs/home/pagurus/notes.txt").apply { writeText("other") }
        ParcelFileDescriptor.AutoCloseOutputStream(provider.openDocument(file, "w", null)).use { it.write("OTH".toByteArray()) }
        assertEquals("OTHer", host.readText())
    }

    @Test
    fun `no root while the rootfs is not there`() {
        install(user = true)
        File(base, "rootfs").renameTo(File(base, "gone"))
        assertEquals(0, provider.queryRoots(null).count)
    }

    @Test
    fun `while Linux files are replaced, other apps see no home and change nothing`() {
        install(user = true)
        val home = rootId()
        val file = provider.createDocument(home, "text/plain", "x")
        val maintenance = LinuxGate.shared.maintain()
        try {
            assertEquals(0, provider.queryRoots(null).count)
            assertThrows(FileNotFoundException::class.java) { provider.queryChildDocuments(home, null, null as String?) }
            assertThrows(FileNotFoundException::class.java) { provider.createDocument(home, "text/plain", "notes") }
            assertThrows(FileNotFoundException::class.java) { provider.openDocument(file, "w", null) }
        } finally {
            maintenance.close()
        }
        assertFalse(File(base, "rootfs/home/pagurus/notes.txt").exists())
        assertEquals(1, provider.queryRoots(null).count)
    }

    @Test
    fun `an open document keeps Linux in use until it is closed`() {
        install(user = true)
        val file = provider.createDocument(rootId(), "text/plain", "notes")
        val document = provider.openDocument(file, "w", null)
        assertThrows(IOException::class.java) { LinuxGate.shared.maintain(timeoutMs = 50) }
        document.close()
        shadowOf(Looper.getMainLooper()).idle()
        LinuxGate.shared.maintain(timeoutMs = 1_000).close()
    }

    @Test
    fun `maintenance reads a document without the provider, and only this provider's`() {
        install(user = true)
        val authority = HomeDocumentsProvider.authority(context)
        val id = provider.createDocument(rootId(), "application/x-tar", "b.tar")
        File(base, "rootfs/home/pagurus/b.tar").writeText("backup")
        fun read(uri: Uri) = HomeDocumentsProvider.read(context, uri, identities)

        assertEquals("backup", read(DocumentsContract.buildDocumentUri(authority, id))!!.use { it.readBytes().decodeToString() })
        assertNull(read(DocumentsContract.buildDocumentUri("other", id)))
        assertNull(read(DocumentsContract.buildRootsUri(authority)))
        val old = DocumentsContract.buildDocumentUri(authority, "/home/pagurus/b.tar")
        assertThrows(FileNotFoundException::class.java) { read(old) }
    }
}
