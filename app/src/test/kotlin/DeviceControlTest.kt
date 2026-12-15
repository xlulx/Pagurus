package io.github.xlulx.pagurus

import io.github.xlulx.pagurus.adb.Device
import io.github.xlulx.pagurus.adb.Endpoint
import io.github.xlulx.pagurus.adb.MaybeRanException
import io.github.xlulx.pagurus.adb.NotAllowedException
import io.github.xlulx.pagurus.adb.ShellResult
import io.github.xlulx.pagurus.agent.AppToolResult
import io.github.xlulx.pagurus.ui.DeviceControl
import io.github.xlulx.pagurus.ui.DeviceLink
import io.github.xlulx.pagurus.ui.DeviceMessage
import io.github.xlulx.pagurus.ui.DeviceTool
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

        var pairing: () -> Unit = {}

        override suspend fun pair(endpoint: Endpoint, code: String) {
            pairing()
            pairError?.let { throw it }
        }

        var failing = false
        var failingPort = -1

        /** Runs while connecting, before [run] asks whether it is still allowed. */
        var connecting: () -> Unit = {}

        /** The command reaches the device, and then the connection breaks. */
        var breakAfterSending = false

        override suspend fun run(endpoint: Endpoint, command: String, allowed: () -> Boolean): ShellResult {
            if (failing && (failingPort < 0 || endpoint.port == failingPort)) throw IOException("connection refused")
            connecting()
            if (!allowed()) throw NotAllowedException()
            commands += command
            if (breakAfterSending) throw MaybeRanException(IOException("connection reset"))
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
        val attempt = control.pairingStarted()
        assertEquals(DeviceMessage.Pairing, control.state.value.message)

        link.pairError = IOException("wrong code")
        assertTrue(control.pair(Endpoint("192.168.1.20", 37000), "123456", attempt).isFailure)
        assertEquals(DeviceMessage.PairFailed("wrong code"), control.state.value.message)
        assertFalse(control.state.value.paired)

        link.pairError = null
        assertTrue(control.pair(Endpoint("192.168.1.20", 37000), "123456", attempt).isSuccess)
        assertTrue(control.state.value.paired)
        assertEquals(true, saved)
    }

    @Test
    fun `a cancelled pairing clears its message`() {
        val control = control()
        val first = control.pairingStarted()
        val second = control.pairingStarted()
        control.pairingCancelled(first)
        assertEquals(DeviceMessage.Pairing, control.state.value.message)
        control.pairingCancelled(second)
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
    fun `the agent's commands run only while device control is on and paired`() = runBlocking {
        val off = control(paired = true).runForAgent("pm list packages")
        assertTrue(off.isError)
        assertTrue(off.text, off.text.startsWith("Device control is off"))

        val unpaired = control().apply { setEnabled(true) }.runForAgent("pm list packages")
        assertTrue(unpaired.text, unpaired.text.startsWith("This device is not paired"))

        val control = control(paired = true)
        control.setEnabled(true)
        assertEquals(AppToolResult("package:android\npackage:com.example\n"), control.runForAgent("pm list packages"))

        link.endpoint = null
        link.failing = true
        val gone = control.runForAgent("pm list packages")
        assertTrue(gone.text, gone.text.startsWith("Wireless debugging is off"))
    }

    @Test
    fun `a stale port is found again`() = runBlocking {
        val control = control(paired = true)
        control.setEnabled(true)
        control.runForAgent("true")
        link.failing = true
        link.endpoint = Endpoint("192.168.1.20", 41000)
        link.failingPort = 40000
        assertEquals(AppToolResult("package:android\npackage:com.example\n"), control.runForAgent("true"))
    }

    @Test
    fun `turned off while connecting, the command is not sent`() = runBlocking {
        val control = control(paired = true)
        control.setEnabled(true)
        link.connecting = { control.setEnabled(false) }
        val result = control.runForAgent("pm uninstall com.example")
        assertTrue(result.text, result.text.startsWith("Device control is off"))
        assertEquals(listOf(Device.WIRELESS_DEBUGGING_OFF), link.commands)
    }

    @Test
    fun `turned off and on again while connecting, the command is not sent`() = runBlocking {
        val control = control(paired = true)
        control.setEnabled(true)
        link.connecting = {
            link.connecting = {}
            control.setEnabled(false)
            link.commands.clear()
            control.setEnabled(true)
        }
        val result = control.runForAgent("pm uninstall com.example")
        assertTrue(result.text, result.text.startsWith("Device control was turned off while this command waited"))
        assertTrue(link.commands.isEmpty())
        assertEquals(AppToolResult("package:android\npackage:com.example\n"), control.runForAgent("true"))
    }

    @Test
    fun `a test outdated by turning off and on does not end a newer one`() {
        val control = control(paired = true)
        control.setEnabled(true)
        var newer = false
        link.connecting = {
            if (!newer) {
                newer = true
                control.setEnabled(false)
                control.setEnabled(true)
                link.connecting = {}
                link.endpoint = null
                control.test()
            }
        }
        control.test()
        assertEquals(DeviceMessage.WirelessDebuggingOff, control.state.value.message)
    }

    @Test
    fun `off, on and off again while connecting, wireless debugging is still turned off`() {
        val control = control(paired = true)
        control.setEnabled(true)
        link.connecting = {
            link.connecting = {}
            control.setEnabled(true)
            control.forget()
            control.setEnabled(false)
        }
        control.setEnabled(false)
        assertFalse(control.state.value.enabled)
        assertEquals(listOf(Device.WIRELESS_DEBUGGING_OFF), link.commands)
    }

    @Test
    fun `turned on again before wireless debugging is turned off, it stays on`() {
        val control = control(paired = true)
        control.setEnabled(true)
        link.connecting = { control.setEnabled(true) }
        control.setEnabled(false)
        assertTrue(control.state.value.enabled)
        assertTrue(link.commands.isEmpty())
    }

    @Test
    fun `forgotten while a stale port is found again, the command is not sent`() = runBlocking {
        val control = control(paired = true)
        control.setEnabled(true)
        control.runForAgent("true")
        link.commands.clear()
        link.failingPort = 40000
        link.failing = true
        link.endpoint = Endpoint("192.168.1.20", 41000)
        link.connecting = { control.forget() }
        val result = control.runForAgent("pm uninstall com.example")
        assertTrue(result.text, result.text.startsWith("This device is not paired"))
        assertTrue(link.commands.isEmpty())
    }

    @Test
    fun `a command that may have run is not sent again, and the agent is told`() = runBlocking {
        val control = control(paired = true)
        control.setEnabled(true)
        control.runForAgent("true")
        link.commands.clear()
        link.breakAfterSending = true
        val result = control.runForAgent("pm uninstall com.example")
        assertTrue(result.isError)
        assertTrue(result.text, result.text.contains("may have run"))
        assertEquals(listOf("pm uninstall com.example"), link.commands)
    }

    @Test
    fun `a pairing started before turning off or forgetting is not saved`() = runBlocking {
        val control = control()
        control.setEnabled(true)
        val attempt = control.pairingStarted()
        control.setEnabled(false)
        assertFalse(control.isCurrent(attempt))
        control.setEnabled(true)
        assertTrue(control.pair(Endpoint("192.168.1.20", 37000), "123456", attempt).isFailure)
        assertFalse(control.state.value.paired)

        val next = control.pairingStarted()
        link.pairing = { control.forget() }
        assertTrue(control.pair(Endpoint("192.168.1.20", 37000), "123456", next).isFailure)
        assertFalse(control.state.value.paired)
        assertEquals(false, saved)
    }

    @Test
    fun `the tool reports the exit code and cuts long output`() {
        assertEquals("(no output)", DeviceTool.output(ShellResult("", 0)))
        assertEquals("not found\n(exit code 127)", DeviceTool.output(ShellResult("not found", 127)))
        assertTrue(DeviceTool.output(ShellResult("x".repeat(60_000), 0)).endsWith("10000 more characters"))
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
