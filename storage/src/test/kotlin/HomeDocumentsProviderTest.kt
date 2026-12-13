package io.github.xlulx.pagurus.storage

import android.Manifest
import android.content.Context
import android.content.pm.ProviderInfo
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.webkit.MimeTypeMap
import io.github.xlulx.pagurus.runtime.LinuxEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.io.File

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
    }
    private val base by lazy { LinuxEnvironment.baseDir(context) }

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
}
