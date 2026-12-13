package io.github.xlulx.pagurus

import android.os.Looper
import io.github.xlulx.pagurus.runtime.LinuxEnvironment
import io.github.xlulx.pagurus.runtime.LinuxGate
import io.github.xlulx.pagurus.ui.LinuxController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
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
