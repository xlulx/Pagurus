package io.github.xlulx.pagurus

import android.content.Context
import android.net.Uri
import android.os.Looper
import io.github.xlulx.pagurus.runtime.LinuxEnvironment
import io.github.xlulx.pagurus.runtime.LinuxGate
import io.github.xlulx.pagurus.ui.ChatController
import io.github.xlulx.pagurus.ui.LinuxController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowToast
import java.io.File

@RunWith(RobolectricTestRunner::class)
class LinuxMaintenanceTest {
    private val context = RuntimeEnvironment.getApplication()
    private val gate = LinuxGate(waitMs = 200)
    private val environment = LinuxEnvironment(context, gate = gate)
    private val controller = LinuxController(environment, CoroutineScope(Dispatchers.Main), gate)
    private val marker = File(LinuxEnvironment.baseDir(context), "rootfs.properties")
    private val stops = mutableListOf<Boolean>()

    init {
        // What stops sessions sees whether new ones are refused.
        controller.stopSessions = { stops += gate.busy }
        File(LinuxEnvironment.baseDir(context), "rootfs").mkdirs()
        marker.writeText("version=4\nsha256=00\n")
    }

    private fun finish() {
        val deadline = System.currentTimeMillis() + 10_000
        do {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        } while (controller.state.busy != null && System.currentTimeMillis() < deadline)
    }

    @Test
    fun `no Linux process or terminal starts while its files are replaced or removed`() {
        val maintenance = gate.maintain()
        assertThrows(LinuxGate.BusyException::class.java) { environment.start(listOf("true")) }
        assertThrows(LinuxGate.BusyException::class.java) { environment.terminalLaunch() }
        maintenance.close()
    }

    @Test
    fun `removing stops the sessions with the gate closed, and opens it after`() {
        controller.remove()
        finish()
        assertEquals("Removed.", controller.state.output)
        assertEquals(listOf(true), stops)
        assertFalse(marker.exists())
        assertFalse(gate.busy)
    }

    @Test
    fun `Linux stays open while a backup is copied and checked, so one that fails its checks never closes it`() {
        val backup = File(context.cacheDir, "home.tar.gz").apply { writeBytes(ByteArray(1000) { it.toByte() }) }
        controller.restoreFrom(Uri.fromFile(backup))
        finish()
        assertTrue(controller.state.backupOutput, controller.state.backupOutput.startsWith("Failed"))
        assertEquals(emptyList<Boolean>(), stops)
        assertFalse(File(context.cacheDir, "restore.tar.gz").exists())
        assertFalse(gate.busy)
    }

    @Test
    fun `a backup kept in Linux is read without its provider, before sessions stop`() {
        // Missing, so that the error shows which way it was read.
        val backup = File(context.cacheDir, "kept-home.tar.gz")
        val uri = Uri.parse("content://${context.packageName}.documents/document/b")
        var stoppedBefore: Int? = null
        controller.backupInLinux = { stoppedBefore = stops.size; if (it == uri) backup.inputStream() else null }
        controller.restoreFrom(uri)
        finish()
        assertEquals(0, stoppedBefore)
        assertTrue(controller.state.backupOutput, controller.state.backupOutput.contains(backup.path))
        assertEquals(emptyList<Boolean>(), stops)
        assertFalse(gate.busy)
    }

    @Test
    fun `a conversation is not deleted, nor forgotten, while Linux is busy`() {
        // Each test has its own application; the controller lives as long as one.
        ChatController::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        val chat = ChatController.get(context)
        val prefs = context.getSharedPreferences("chat", Context.MODE_PRIVATE)
        prefs.edit().putString("last_conversation", "c1").commit()
        val maintenance = LinuxGate.shared.maintain()
        try {
            chat.actions.deleteConversation("c1")
        } finally {
            maintenance.close()
        }
        assertEquals("c1", prefs.getString("last_conversation", null))
        assertTrue(ShadowToast.getTextOfLatestToast().contains("Linux is busy"))
        chat.actions.deleteConversation("c1")
        val deadline = System.currentTimeMillis() + 10_000
        while (prefs.contains("last_conversation") && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertNull(prefs.getString("last_conversation", null))
    }

    @Test
    fun `a message is not sent while Linux is busy, and stays where it was written`() {
        ChatController::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        val chat = ChatController.get(context)
        chat.actions.editDraft("hello")
        val maintenance = LinuxGate.shared.maintain()
        try {
            chat.actions.send("hello")
        } finally {
            maintenance.close()
        }
        assertEquals("hello", chat.draft)
        assertTrue(chat.state.items.isEmpty())
        assertEquals(context.getString(R.string.chat_not_sent), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun `Linux work outlives the screen that started it`() {
        val first = LinuxController.get(context)
        assertSame(first, LinuxController.get(context))
    }

    @Test
    fun `while Linux is still in use, nothing is removed`() {
        val use = gate.enter()
        controller.remove()
        finish()
        assertTrue(controller.state.output, controller.state.output.startsWith("Failed: Linux is still in use"))
        assertTrue(marker.exists())
        assertFalse(gate.busy)
        use.close()
    }
}
