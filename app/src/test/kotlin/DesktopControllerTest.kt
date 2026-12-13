package io.github.xlulx.pagurus

import io.github.xlulx.pagurus.ui.DesktopCommandResult
import io.github.xlulx.pagurus.ui.DesktopController
import io.github.xlulx.pagurus.ui.DesktopMessages
import io.github.xlulx.pagurus.ui.DesktopSession
import io.github.xlulx.pagurus.ui.DesktopStatus
import io.github.xlulx.pagurus.ui.desktopScaleArgument
import io.github.xlulx.pagurus.ui.parseDesktopStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class DesktopControllerTest {
    private val commands = mutableListOf<List<String>>()
    private var status = "stopped auto"
    private var prepared = true
    private var launches = 0
    private var shows = 0
    private var starts = 0
    private val process = FakeProcess()
    private val session = DesktopSession()

    private fun controller() = DesktopController(
        scope = CoroutineScope(Dispatchers.Unconfined),
        command = { args, _ ->
            commands += args
            when (args.first()) {
                "status" -> DesktopCommandResult(0, "$status\n")
                "reset" -> DesktopCommandResult(0, "Defaults again.\n")
                "scale" -> if (args[1] == "3") DesktopCommandResult(null, "") else DesktopCommandResult(0, "")
                else -> DesktopCommandResult(0, "")
            }
        },
        launch = { launches++; process },
        prepare = { prepared },
        show = { shows++ },
        messages = DesktopMessages(failed = "could not start", stopped = "stopped", scaleFailed = "no scale", linuxBusy = "busy"),
        session = session,
        io = Dispatchers.Unconfined,
    ).also { it.started = { starts++ } }

    @Test
    fun `reads the status`() {
        assertEquals(DesktopStatus.RUNNING to 1.5f, parseDesktopStatus("running 1.5\n"))
        assertEquals(DesktopStatus.INSTALLED to null, parseDesktopStatus("stopped auto"))
        assertEquals(DesktopStatus.NOT_INSTALLED to null, parseDesktopStatus("missing auto"))
        assertNull(parseDesktopStatus("bash: pagurus-desktop: not found"))
    }

    @Test
    fun `scales as pagurus-desktop takes them`() {
        assertEquals("auto", desktopScaleArgument(null))
        assertEquals("1", desktopScaleArgument(1f))
        assertEquals("1.5", desktopScaleArgument(1.5f))
    }

    @Test
    fun `refresh shows what Linux has`() {
        status = "missing 2"
        val desktop = controller()
        desktop.refresh()
        assertEquals(DesktopStatus.NOT_INSTALLED, desktop.state.status)
        assertEquals(2f, desktop.state.scale)
        assertFalse(desktop.state.busy)
    }

    @Test
    fun `open starts the desktop once and shows it`() {
        val desktop = controller()
        desktop.refresh()
        desktop.open()
        assertEquals(1, launches)
        assertEquals(1, shows)
        assertEquals(1, starts)
        assertEquals(DesktopStatus.RUNNING, desktop.state.status)
        assertTrue(session.running.value)

        desktop.open()
        assertEquals(1, launches)
        assertEquals(2, shows)
        process.exit(0)
    }

    @Test
    fun `open checks again whether it runs`() {
        status = "running auto"
        val desktop = controller()
        desktop.refresh()
        status = "stopped auto"
        desktop.open()
        assertEquals(1, launches)

        // labwc has not started yet: ours still runs.
        val other = controller()
        other.open()
        assertEquals(1, launches)
        assertEquals(2, shows)
        assertEquals(DesktopStatus.RUNNING, other.state.status)
        process.exit(0)
    }

    @Test
    fun `without the compositor nothing starts`() {
        prepared = false
        val desktop = controller()
        desktop.open()
        assertEquals(0, launches)
        assertEquals(0, shows)
        assertEquals("could not start", desktop.state.message)
    }

    @Test
    fun `stop stops it and reads the status again`() {
        val desktop = controller()
        desktop.open()
        status = "stopped auto"
        desktop.stop()
        assertEquals(listOf(listOf("status"), listOf("stop"), listOf("status")), commands)
        assertTrue(process.destroyed)
        assertEquals(DesktopStatus.INSTALLED, desktop.state.status)
        process.exit(143)
        waitUntil { !session.running.value }
        assertNull(desktop.state.message)
    }

    @Test
    fun `a desktop that ends by itself says why`() {
        val desktop = controller()
        desktop.open()
        process.print("pagurus-desktop: the packages could not be installed\n")
        process.exit(1)
        waitUntil { desktop.state.status == DesktopStatus.INSTALLED }
        assertEquals("pagurus-desktop: the packages could not be installed", desktop.state.message)
    }

    @Test
    fun `scale and reset run in Linux`() {
        val desktop = controller()
        desktop.scale(1.5f)
        assertEquals(1.5f, desktop.state.scale)
        desktop.scale(null)
        desktop.reset()
        assertEquals(listOf(listOf("scale", "1.5"), listOf("scale", "auto"), listOf("reset")), commands)
        assertEquals("Defaults again.", desktop.state.message)
    }

    @Test
    fun `a scale that does not finish in time says so`() {
        val desktop = controller()
        desktop.scale(3f)
        assertEquals("no scale", desktop.state.message)
        desktop.scale(2f)
        assertNull(desktop.state.message)
    }

    @Test
    fun `before Linux files change, the desktop is stopped and waited for`() {
        session.start({ process }) { _, _ -> }
        val stopped = CountDownLatch(1)
        thread { session.blockAndStop(); stopped.countDown() }
        waitUntil { process.destroyed }
        assertFalse(stopped.await(200, TimeUnit.MILLISECONDS))
        process.exit(143)
        assertTrue(stopped.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun `a desktop that does not stop stops the file changes`() {
        session.start({ process }) { _, _ -> }
        assertThrows(IllegalStateException::class.java) { session.blockAndStop(timeoutSeconds = 0) }
        process.exit(0)
    }

    @Test
    fun `no desktop starts while Linux files change`() {
        session.blockAndStop()
        val desktop = controller()
        desktop.open()
        assertEquals(0, launches)
        assertEquals("busy", desktop.state.message)
        assertFalse(session.running.value)

        session.unblock()
        desktop.open()
        assertEquals(1, launches)
        process.exit(0)
    }

    private fun waitUntil(condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!condition()) {
            check(System.currentTimeMillis() < end) { "timed out" }
            Thread.sleep(10)
        }
    }

    private class FakeProcess : Process() {
        private val output = PipedOutputStream()
        private val input = PipedInputStream(output)
        private val done = CountDownLatch(1)
        private var status = 0
        @Volatile var destroyed = false

        fun print(text: String) = output.write(text.toByteArray())

        fun exit(code: Int) {
            status = code
            output.close()
            done.countDown()
        }

        override fun getOutputStream(): OutputStream = OutputStream.nullOutputStream()
        override fun getInputStream(): InputStream = input
        override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun waitFor(): Int {
            done.await()
            return status
        }
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = done.await(timeout, unit)
        override fun exitValue(): Int = if (done.count == 0L) status else throw IllegalThreadStateException()
        override fun destroy() {
            destroyed = true
        }
    }
}
