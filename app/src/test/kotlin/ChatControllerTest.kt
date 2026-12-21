package io.github.xlulx.pagurus

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Looper
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import io.github.xlulx.pagurus.agent.PermissionMode
import io.github.xlulx.pagurus.runtime.LinuxEnvironment
import io.github.xlulx.pagurus.runtime.LinuxGate
import io.github.xlulx.pagurus.ui.ChatController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatControllerTest {
    /** Gives "slow" once [release] opens, and refuses "denied" as a revoked grant would. */
    class FilesProvider : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor? = null
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            if (uri.lastPathSegment == "target") {
                beforeWrite()
                return ParcelFileDescriptor.open(saved, ParcelFileDescriptor.parseMode("rwt"))
            }
            if (uri.lastPathSegment == "denied") throw SecurityException("permission revoked")
            opened.countDown()
            release.await(10, TimeUnit.SECONDS)
            val file = File.createTempFile("attachment", ".txt").apply { writeText("hello") }
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        companion object {
            var opened = CountDownLatch(1)
            var release = CountDownLatch(1)
            var beforeWrite: () -> Unit = {}
            val saved: File by lazy { File.createTempFile("saved", ".txt") }
        }
    }

    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()

    private fun newChat(): ChatController {
        // Each test has its own application; the controller lives as long as one.
        ChatController::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        Robolectric.setupContentProvider(FilesProvider::class.java, AUTHORITY)
        FilesProvider.opened = CountDownLatch(1)
        FilesProvider.release = CountDownLatch(1)
        return ChatController.get(context)
    }

    private fun savedConversation(): String {
        val id = "33333333-3333-3333-3333-333333333333"
        val rootfs = File(LinuxEnvironment.baseDir(context), "rootfs")
        File(rootfs, "root/.claude/projects/-root/$id.jsonl").apply {
            parentFile!!.mkdirs()
            writeText("""{"type":"user","message":{"role":"user","content":"saved"}}""" + "\n")
        }
        return id
    }

    private fun idleUntil(done: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!done() && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    @Test
    fun `each choice shows at once and the next one builds on it`() {
        val chat = ChatController.get(context)
        // The sheet changes what it is shown, so a choice the screen missed would undo the one before.
        chat.actions.setOptions(chat.options.copy(model = "opus"))
        assertEquals("opus", chat.options.model)
        chat.actions.setOptions(chat.options.copy(effort = "low"))
        assertEquals("opus", chat.options.model)
        assertEquals("low", chat.options.effort)
        chat.actions.setOptions(chat.options.copy(permissionMode = PermissionMode.PLAN))
        assertEquals(PermissionMode.PLAN, chat.options.permissionMode)
        assertEquals("opus", chat.options.model)
        assertEquals("low", chat.options.effort)
    }

    @Test
    fun `a file is saved as it was when its target was opened, not what the target's app makes of its path`() {
        val chat = newChat()
        val rootfs = File(LinuxEnvironment.baseDir(context), "rootfs")
        val report = File(rootfs, "root/report.txt").apply { parentFile!!.mkdirs(); writeText("report") }
        val secret = File(rootfs.parentFile, "secret.txt").apply { writeText("secret") }
        FilesProvider.beforeWrite = {
            report.delete()
            Files.createSymbolicLink(report.toPath(), secret.toPath())
        }
        ShadowToast.reset()

        chat.saveFile("/root/report.txt", Uri.parse("content://$AUTHORITY/target"))
        idleUntil { ShadowToast.getLatestToast() != null }

        assertEquals(context.getString(R.string.file_saved, "report.txt"), ShadowToast.getTextOfLatestToast())
        assertEquals("report", FilesProvider.saved.readText())
    }

    @Test
    fun `a file another app is slow to give keeps no Linux maintenance waiting`() {
        val chat = newChat()
        chat.addAttachments(listOf(Uri.parse("content://$AUTHORITY/slow")))
        chat.actions.editDraft("hi")
        chat.actions.send("hi")
        try {
            assertTrue(FilesProvider.opened.await(5, TimeUnit.SECONDS))
            LinuxGate.shared.maintain(timeoutMs = 1_000).close()
        } finally {
            FilesProvider.release.countDown()
        }
        idleUntil { !chat.attaching }
        assertFalse(chat.attaching)
    }

    @Test
    fun `a different conversation can read an attachment while the first provider is stalled`() {
        val chat = newChat()
        val saved = savedConversation()
        chat.addAttachments(listOf(Uri.parse("content://$AUTHORITY/slow")))
        chat.actions.send("first")
        try {
            assertTrue(FilesProvider.opened.await(5, TimeUnit.SECONDS))
            chat.actions.openConversation(saved)
            idleUntil { chat.state.sessionId == saved }
            assertEquals(saved, chat.state.sessionId)
            assertFalse(chat.attaching)
            chat.addAttachments(listOf(Uri.parse("content://$AUTHORITY/denied")))
            chat.actions.send("second")
            idleUntil { !chat.attaching }
            assertFalse(chat.attaching)
            assertEquals("second", chat.draft)
            assertEquals(1L, FilesProvider.release.count)
        } finally {
            FilesProvider.release.countDown()
        }
    }

    @Test
    fun `a file that can no longer be read keeps the message and its files, and no use of Linux`() {
        val chat = newChat()
        chat.addAttachments(listOf(Uri.parse("content://$AUTHORITY/denied")))
        chat.actions.editDraft("hi")
        chat.actions.send("hi")
        idleUntil { !chat.attaching }
        assertFalse(chat.attaching)
        assertEquals("hi", chat.draft)
        assertEquals(1, chat.pendingAttachments.size)
        assertTrue(ShadowToast.getTextOfLatestToast(), ShadowToast.getTextOfLatestToast().contains("permission revoked"))
        LinuxGate.shared.maintain(timeoutMs = 100).close()
    }

    private companion object {
        const val AUTHORITY = "io.github.xlulx.pagurus.test.files"
    }
}
