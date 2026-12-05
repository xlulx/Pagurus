package io.github.xlulx.pagurus

import io.github.xlulx.pagurus.adb.Device
import io.github.xlulx.pagurus.adb.Endpoint
import io.github.xlulx.pagurus.adb.ShellResult
import io.github.xlulx.pagurus.ui.DeviceControl
import io.github.xlulx.pagurus.ui.DeviceLink
import io.github.xlulx.pagurus.ui.DeviceMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class DeviceControlTest {
    private class FakeLink : DeviceLink {
        var endpoint: Endpoint? = Endpoint("192.168.1.20", 40000)
        var pairError: Exception? = null
        var output = ShellResult("package:android\npackage:com.example\n", 0)
        val commands = mutableListOf<String>()
        var forgotten = false

        override suspend fun findConnect() = endpoint

        override suspend fun pair(endpoint: Endpoint, code: String) {
            pairError?.let { throw it }
        }

        override suspend fun run(endpoint: Endpoint, command: String): ShellResult {
            commands += command
            return output
        }

        override fun forget() {
            forgotten = true
        }
    }

    private val link = FakeLink()
    private var saved: Boolean? = null

    private fun control(paired: Boolean = false) =
        DeviceControl(link, CoroutineScope(Dispatchers.Unconfined), paired) { saved = it }

    @Test
    fun `starts off, even when paired before`() {
        val control = control(paired = true)
        assertFalse(control.state.value.enabled)
        assertTrue(control.state.value.paired)
    }

    @Test
    fun `pairing saves the pairing, and a failure says why`() = runBlocking {
        val control = control()
        control.setEnabled(true)
        control.pairingStarted()
        assertEquals(DeviceMessage.Pairing, control.state.value.message)

        link.pairError = IOException("wrong code")
        assertTrue(control.pair(Endpoint("192.168.1.20", 37000), "123456").isFailure)
        assertEquals(DeviceMessage.PairFailed("wrong code"), control.state.value.message)
        assertFalse(control.state.value.paired)

        link.pairError = null
        assertTrue(control.pair(Endpoint("192.168.1.20", 37000), "123456").isSuccess)
        assertTrue(control.state.value.paired)
        assertEquals(true, saved)
    }

    @Test
    fun `a cancelled pairing clears its message`() {
        val control = control()
        control.pairingStarted()
        control.pairingCancelled()
        assertEquals(null, control.state.value.message)
    }

    @Test
    fun `the test lists packages, or says wireless debugging is off`() {
        val control = control(paired = true)
        control.setEnabled(true)
        control.test()
        assertEquals(DeviceMessage.Connected(2), control.state.value.message)
        assertEquals(listOf(Device.LIST_PACKAGES), link.commands)

        link.endpoint = null
        control.test()
        assertEquals(DeviceMessage.WirelessDebuggingOff, control.state.value.message)

        link.endpoint = Endpoint("192.168.1.20", 40000)
        link.output = ShellResult("Security exception", 1)
        control.test()
        assertEquals(DeviceMessage.Failed("Security exception"), control.state.value.message)
    }

    @Test
    fun `turning off also turns wireless debugging off`() {
        val control = control(paired = true)
        control.setEnabled(true)
        control.setEnabled(false)
        assertFalse(control.state.value.enabled)
        assertEquals(listOf(Device.WIRELESS_DEBUGGING_OFF), link.commands)
    }

    @Test
    fun `forgetting deletes the key`() {
        val control = control(paired = true)
        control.forget()
        assertTrue(link.forgotten)
        assertFalse(control.state.value.paired)
        assertEquals(false, saved)
    }
}
