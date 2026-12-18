package io.github.xlulx.pagurus

import io.github.xlulx.pagurus.ui.DesktopCommandResult
import io.github.xlulx.pagurus.ui.DesktopController
import io.github.xlulx.pagurus.ui.DesktopMessages
import io.github.xlulx.pagurus.ui.DesktopReport
import io.github.xlulx.pagurus.ui.DesktopRun
import io.github.xlulx.pagurus.ui.DesktopSession
import io.github.xlulx.pagurus.ui.DesktopStatus
import io.github.xlulx.pagurus.ui.desktopAutoZoom
import io.github.xlulx.pagurus.ui.desktopInstallProgress
import io.github.xlulx.pagurus.ui.desktopOutputScale
import io.github.xlulx.pagurus.ui.desktopScaleArgument
import io.github.xlulx.pagurus.ui.parseDesktopStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class DesktopControllerTest {
    private val commands = mutableListOf<List<String>>()
    private var status = "installed auto mobile"
    private var statusExit: Int? = 0
    private var prepared = true
    private var preparing: () -> Unit = {}
    private var reading: () -> Unit = {}
    private var launches = 0
    @Volatile private var shows = 0
    private var starts = 0
    private var process = FakeProcess()
    private val session = DesktopSession()
    private var installs = 0
    private var shellFails = false
    @Volatile private var shellUp = true
    private val prepares = mutableListOf<Boolean>()
    private val zooms = mutableListOf<Float>()

    private fun controller(launch: () -> Process = { process }) = DesktopController(
        scope = CoroutineScope(Dispatchers.Unconfined),
        command = { args, _ ->
            commands += args
            when (args.first()) {
                "status" -> DesktopCommandResult(statusExit, "$status\n").also { reading() }
                "reset" -> DesktopCommandResult(0, "Defaults again.\n")
                "shell" -> if (shellFails) DesktopCommandResult(1, "the desktop did not answer\n") else DesktopCommandResult(0, "desktop\n")
                "scale" -> if (args.last() == "3") DesktopCommandResult(null, "") else DesktopCommandResult(0, "")
                else -> DesktopCommandResult(0, "")
            }
        },
        startInstall = { installs++; process },
        launch = { launches++; launch() },
        prepare = { prepares += it; preparing(); prepared },
        shellReady = { shellUp },
        show = { shows++ },
        zoom = { zooms += it },
        autoZoom = { mobile -> if (mobile) 2.75f else 1.5f },
        messages = DesktopMessages(
            failed = "could not start",
            stopped = "stopped",
            scaleFailed = "no scale",
            linuxBusy = "busy",
            installFailed = "not installed",
        ),
        session = session,
        io = Dispatchers.Unconfined,
        shellPollMs = 5,
    ).also { it.starting = { starts++ } }

    @Test
    fun `reads the status`() {
        assertEquals(DesktopReport(true, 1.5f, mobileShell = true), parseDesktopStatus("installed 1.5 mobile\n"))
        assertEquals(DesktopReport(false, null, mobileShell = false), parseDesktopStatus("missing auto desktop"))
        assertNull(parseDesktopStatus("installed auto"))
        assertNull(parseDesktopStatus("installed auto plasma"))
        assertNull(parseDesktopStatus("bash: pagurus-desktop: not found"))
    }

    @Test
    fun `scales as pagurus-desktop takes them`() {
        assertEquals("auto", desktopScaleArgument(null))
        assertEquals("1", desktopScaleArgument(1f))
        assertEquals("1.5", desktopScaleArgument(1.5f))
    }

    @Test
    fun `the screen is zoomed to the scale on opening and when it is chosen`() {
        status = "installed 1.5 mobile"
        val desktop = controller()
        desktop.refresh()
        desktop.open()
        desktop.scale(null)
        desktop.scale(2f)
        desktop.scale(3f)
        assertEquals(listOf(1.5f, 2.75f, 2f), zooms)
        assertEquals(listOf("2", "3", "2"), commands.filter { it.first() == "output-scale" }.map { it.last() })
        process.exit(0)
    }

    @Test
    fun `switching the shell gives it its own scale, when none is chosen`() {
        val desktop = controller()
        desktop.refresh()
        desktop.switchShell()
        assertEquals(listOf(1.5f), zooms)
        assertEquals(listOf("output-scale", "2"), commands.last())
        status = "installed 1 mobile"
        desktop.refresh()
        desktop.switchShell()
        assertEquals(listOf(1.5f, 1f), zooms)
    }

    @Test
    fun `auto zoom is the phone's own size for the mobile shell, about 1280x720 for the desktop one`() {
        assertEquals(2.75f, desktopAutoZoom(mobileShell = true, density = 2.625f, widthPx = 1080, heightPx = 2400))
        assertEquals(1f, desktopAutoZoom(mobileShell = true, density = 0.75f, widthPx = 480, heightPx = 800))
        assertEquals(1.5f, desktopAutoZoom(mobileShell = false, density = 2.625f, widthPx = 1080, heightPx = 2400))
        assertEquals(1.5f, desktopAutoZoom(mobileShell = false, density = 2.625f, widthPx = 2400, heightPx = 1080))
        assertEquals(1f, desktopAutoZoom(mobileShell = false, density = 1f, widthPx = 1280, heightPx = 720))
    }

    @Test
    fun `on a tablet auto zoom is Android's own size for both shells`() {
        // 1176 x 785 dp: fitting 1280x720 would give 1.5.
        assertEquals(1.75f, desktopAutoZoom(mobileShell = false, density = 1.7f, widthPx = 2000, heightPx = 1335))
        assertEquals(1.75f, desktopAutoZoom(mobileShell = true, density = 1.7f, widthPx = 1335, heightPx = 2000))
    }

    @Test
    fun `KWin draws at the whole scale at or above the zoom`() {
        assertEquals(listOf(1, 2, 2, 3, 3), listOf(1f, 1.5f, 2f, 2.75f, 3f).map(::desktopOutputScale))
    }

    @Test
    fun `switching the shell runs in Linux, keeps the new shell and says why it failed`() {
        val desktop = controller()
        var switched = 0
        desktop.refresh()
        assertTrue(desktop.state.mobileShell)
        desktop.switchShell { switched++ }
        assertEquals(listOf(listOf("shell", "toggle")), commands.filter { it.first() == "shell" })
        assertEquals(null, desktop.state.message)
        assertFalse(desktop.state.mobileShell)
        assertEquals(1, switched)
        shellFails = true
        desktop.switchShell { switched++ }
        assertEquals("the desktop did not answer", desktop.state.message)
        assertFalse(desktop.state.mobileShell)
        assertEquals(1, switched)
    }

    @Test
    fun `refresh shows whether it is installed`() {
        status = "missing 2 mobile"
        val desktop = controller()
        assertNull(desktop.state.status)
        desktop.refresh()
        assertEquals(DesktopStatus.NOT_INSTALLED, desktop.state.status)
        assertEquals(2f, desktop.state.scale)
        assertFalse(desktop.state.busy)
    }

    @Test
    fun `a timed out status cannot publish partial output`() {
        val desktop = controller()
        statusExit = null
        desktop.refresh()
        assertEquals(DesktopStatus.UNREADABLE, desktop.state.status)
        assertFalse(desktop.state.busy)
        statusExit = 0
        desktop.refresh()
        assertEquals(DesktopStatus.INSTALLED, desktop.state.status)
    }

    @Test
    fun `a failed scale reads back the saved value and keeps the error`() {
        val desktop = controller()
        status = "installed 1.5 mobile"
        desktop.scale(3f)
        assertEquals(1.5f, desktop.state.scale)
        assertEquals("no scale", desktop.state.message)
    }

    @Test
    fun `the compositor can open without launching the desktop`() {
        val desktop = controller()
        desktop.actions.openCompositor()
        assertEquals(listOf(0, 1, 0), listOf(launches, shows, starts))
    }

    @Test
    fun `a status Linux does not give can be checked again`() {
        status = "bash: pagurus-desktop: not found"
        val desktop = controller()
        desktop.refresh()
        assertEquals(DesktopStatus.UNREADABLE, desktop.state.status)
        assertEquals("bash: pagurus-desktop: not found", desktop.state.message)
        assertFalse(desktop.state.busy)

        status = "installed auto mobile"
        desktop.refresh()
        assertEquals(DesktopStatus.INSTALLED, desktop.state.status)
        assertNull(desktop.state.message)
    }

    @Test
    fun `a status read before Linux files changed is not offered`() {
        val desktop = controller()
        desktop.refresh()
        desktop.forgetStatus()
        assertNull(desktop.state.status)

        reading = { desktop.forgetStatus() }
        desktop.refresh()
        assertNull(desktop.state.status)

        reading = {}
        desktop.refresh()
        assertEquals(DesktopStatus.INSTALLED, desktop.state.status)
    }

    @Test
    fun `a refresh asked for while the status is read follows that read`() {
        val desktop = controller()
        reading = {
            reading = {}
            // Linux changed while it was read, then the tab came back.
            desktop.forgetStatus()
            desktop.refresh()
        }
        desktop.refresh()
        assertEquals(DesktopStatus.INSTALLED, desktop.state.status)
        assertEquals(2, commands.count { it.first() == "status" })
    }

    @Test
    fun `a stop asked for while it is prepared cancels that open, not later ones`() {
        val desktop = controller()
        desktop.refresh()
        preparing = { session.stop() }
        desktop.open()
        assertEquals(listOf(0, 0), listOf(launches, shows))
        assertEquals(DesktopRun.STOPPED, session.run.value)

        preparing = {}
        desktop.open()
        assertEquals(listOf(1, 1), listOf(launches, shows))
        process.exit(0)
    }

    @Test
    fun `open starts the desktop once and shows it`() {
        val desktop = controller()
        desktop.refresh()
        desktop.open()
        assertEquals(listOf(1, 1, 1), listOf(launches, shows, starts))
        assertEquals(DesktopStatus.RUNNING, desktop.state.status)
        assertEquals(DesktopRun.RUNNING, session.run.value)

        desktop.open()
        assertEquals(1, launches)
        assertEquals(2, shows)
        process.exit(0)
    }

    @Test
    fun `its screen opens once the shell is up, loading until then`() {
        shellUp = false
        val desktop = controller()
        desktop.refresh()
        desktop.open()
        assertEquals(listOf(true), prepares)
        assertTrue(desktop.state.loading)
        assertTrue(desktop.state.busy)
        assertEquals(0, shows)
        shellUp = true
        waitUntil { shows == 1 }
        waitUntil { !desktop.state.loading && !desktop.state.busy }
        process.exit(0)
    }

    @Test
    fun `stopped while loading, its screen does not open`() {
        shellUp = false
        val desktop = controller()
        desktop.open()
        assertTrue(desktop.state.loading)
        desktop.stop()
        process.exit(0)
        waitUntil { !desktop.state.loading && !desktop.state.busy }
        shellUp = true
        Thread.sleep(50)
        assertEquals(0, shows)
    }

    @Test
    fun `the compositor starts for the kept shell`() {
        status = "installed auto desktop"
        val desktop = controller()
        desktop.refresh()
        desktop.open()
        assertEquals(listOf(false), prepares)
        process.exit(0)
    }

    @Test
    fun `whether it runs comes from the session, for every screen`() {
        controller().open()
        // A screen made again, as after a rotation.
        val other = controller()
        other.refresh()
        assertEquals(DesktopStatus.RUNNING, other.state.status)
        other.open()
        assertEquals(1, launches)

        process.exit(0)
        waitUntil { other.state.status == DesktopStatus.INSTALLED }
        process = FakeProcess()
        other.open()
        assertEquals(2, launches)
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
    fun `stop closes its input and waits for it to end`() {
        val desktop = controller()
        desktop.refresh()
        desktop.open()
        desktop.stop()
        assertTrue(process.inputClosed)
        assertEquals(DesktopRun.STOPPING, session.run.value)
        assertTrue(desktop.state.busy)
        assertEquals(DesktopStatus.RUNNING, desktop.state.status)

        process.exit(0)
        waitUntil { desktop.state.status == DesktopStatus.INSTALLED }
        assertFalse(desktop.state.busy)
        assertNull(desktop.state.message)
    }

    @Test
    fun `a desktop that ends by itself says why`() {
        val desktop = controller()
        desktop.refresh()
        desktop.open()
        process.print("pagurus-desktop: the desktop is not installed\n")
        process.exit(1)
        waitUntil { desktop.state.status == DesktopStatus.INSTALLED }
        assertEquals("pagurus-desktop: the desktop is not installed", desktop.state.message)
    }

    @Test
    fun `a known status is read again without disabling anything, and an open asked for meanwhile follows`() {
        val desktop = controller()
        reading = { assertTrue(desktop.state.busy) }
        desktop.refresh()
        assertEquals(DesktopStatus.INSTALLED, desktop.state.status)
        var busyWhileChecking: Boolean? = null
        reading = {
            busyWhileChecking = desktop.state.busy
            desktop.open()
        }
        desktop.refresh()
        assertEquals(false, busyWhileChecking)
        assertEquals(listOf(listOf("status"), listOf("status")), commands.take(2))
        waitUntil { shows == 1 }
        assertEquals(1, launches)
    }

    @Test
    fun `a status forgotten during a quiet read is read again when asked, and an open asked for before is dropped`() {
        val desktop = controller()
        desktop.refresh()
        var once = true
        reading = {
            if (once) {
                once = false
                desktop.open()
                desktop.forgetStatus()
                assertTrue(desktop.state.busy)
                desktop.refresh()
            }
        }
        desktop.refresh()
        assertEquals(List(3) { listOf("status") }, commands)
        assertEquals(DesktopStatus.INSTALLED, desktop.state.status)
        assertFalse(desktop.state.busy)
        assertEquals(0, launches)
    }

    @Test
    fun `scale and reset run in Linux`() {
        val desktop = controller()
        desktop.scale(1.5f)
        assertEquals(1.5f, desktop.state.scale)
        desktop.open()
        desktop.scale(null)
        desktop.reset()
        assertEquals(
            listOf(
                listOf("scale", "1.5"), listOf("output-scale", "2"), listOf("output-scale", "2"),
                // Auto: the desktop shell's own zoom, the shell it starts with.
                listOf("scale", "auto"), listOf("output-scale", "2"), listOf("reset"),
            ),
            commands,
        )
        assertEquals("Defaults again.", desktop.state.message)
        process.exit(0)
    }

    @Test
    fun `a scale chosen during other work follows it, the latest choice only`() {
        val desktop = controller()
        reading = { desktop.scale(2f); desktop.scale(1.5f) }
        desktop.refresh()
        assertEquals(listOf(listOf("status"), listOf("scale", "1.5"), listOf("output-scale", "2")), commands)
        assertEquals(1.5f, desktop.state.scale)
        assertFalse(desktop.state.busy)
    }

    @Test
    fun `the scale chosen last wins, even the kept one`() {
        status = "installed 1 mobile"
        val desktop = controller()
        desktop.refresh()
        reading = {
            desktop.scale(2f)
            assertEquals(2f, desktop.chosenScale)
            desktop.scale(1f)
            assertEquals(1f, desktop.chosenScale)
        }
        desktop.refresh()
        assertEquals(listOf("scale", "1"), commands.last { it.first() == "scale" })
        assertEquals(1f, desktop.state.scale)
        assertEquals(1f, desktop.chosenScale)
    }

    @Test
    fun `Auto chosen during other work is a choice too`() {
        status = "installed 1 mobile"
        val desktop = controller()
        desktop.refresh()
        reading = {
            desktop.scale(null)
            assertNull(desktop.chosenScale)
            desktop.scale(1f)
        }
        desktop.refresh()
        assertEquals(listOf("scale", "1"), commands.last { it.first() == "scale" })
        assertEquals(1f, desktop.state.scale)
    }

    @Test
    fun `a scale chosen while Linux files change is forgotten`() {
        val desktop = controller()
        reading = { desktop.scale(2f); desktop.forgetStatus() }
        desktop.refresh()
        assertEquals(listOf(listOf("status")), commands)
    }

    @Test
    fun `reads install progress`() {
        assertEquals(42, desktopInstallProgress("progress 42\n"))
        assertEquals(100, desktopInstallProgress("progress 250"))
        assertNull(desktopInstallProgress("Unpacking kwin-wayland"))
        assertNull(desktopInstallProgress("progress"))
    }

    @Test
    fun `installs in the background with its progress, then reads the status`() {
        status = "missing auto mobile"
        val desktop = controller()
        desktop.refresh()
        status = "installed auto mobile"
        process.print("progress 0\nprogress 40\nUnpacking\n")
        val installing = thread { desktop.install() }
        waitUntil { desktop.state.installProgress == 40 }
        assertTrue(desktop.state.busy)
        assertTrue(session.installing.value)
        assertEquals(1, starts)
        process.print("progress 30\n")
        process.exit(0)
        installing.join(5_000)
        // Left open: closing it stops the install.
        assertFalse(process.inputClosed)
        assertNull(desktop.state.installProgress)
        assertEquals(DesktopStatus.INSTALLED, desktop.state.status)
        assertFalse(desktop.state.busy)
        waitUntil { !session.installing.value }
        assertEquals(0, launches)
    }

    @Test
    fun `a failed install says why and offers it again`() {
        status = "missing auto mobile"
        val desktop = controller()
        desktop.refresh()
        process.print("progress 10\nE: Unable to fetch some archives\n")
        process.exit(1)
        desktop.install()
        assertEquals("E: Unable to fetch some archives", desktop.state.message)
        assertNull(desktop.state.installProgress)
        assertEquals(DesktopStatus.NOT_INSTALLED, desktop.state.status)
        waitUntil { !session.installing.value }
    }

    @Test
    fun `an install keeps its progress while Linux files change, then says why it failed`() {
        status = "missing auto mobile"
        val desktop = controller()
        desktop.refresh()
        process.print("progress 20\n")
        val installing = thread { desktop.install() }
        waitUntil { desktop.state.installProgress == 20 }
        desktop.forgetStatus()
        assertEquals(20, desktop.state.installProgress)
        process.print("progress 60\nE: Unable to fetch some archives\n")
        waitUntil { desktop.state.installProgress == 60 }
        process.exit(1)
        installing.join(5_000)
        assertNull(desktop.state.installProgress)
        assertEquals("E: Unable to fetch some archives", desktop.state.message)
    }

    @Test
    fun `Exit stops a running install, and that is no failure to show`() {
        status = "missing auto mobile"
        val desktop = controller()
        desktop.refresh()
        process.print("progress 20\n")
        val installing = thread { desktop.install() }
        waitUntil { desktop.state.installProgress == 20 }
        session.stop()
        // proot ignores SIGTERM: pagurus-desktop ends the install once its input closes.
        assertTrue(process.inputClosed)
        assertFalse(process.destroyed)
        process.print("E: Sub-process interrupted\n")
        process.exit(143)
        installing.join(5_000)
        assertNull(desktop.state.message)
        assertNull(desktop.state.installProgress)
        assertEquals(DesktopStatus.NOT_INSTALLED, desktop.state.status)
        waitUntil { !session.installing.value }
    }

    @Test
    fun `the tab's Stop ends an install as Exit does`() {
        status = "missing auto mobile"
        val desktop = controller()
        desktop.refresh()
        process.print("progress 20\n")
        val installing = thread { desktop.install() }
        waitUntil { desktop.state.installProgress == 20 }
        desktop.stop()
        assertTrue(process.inputClosed)
        process.exit(143)
        installing.join(5_000)
        assertNull(desktop.state.message)
        assertNull(desktop.state.installProgress)
        assertEquals(DesktopStatus.NOT_INSTALLED, desktop.state.status)
    }

    @Test
    fun `no install starts while Linux files change`() {
        val block = session.blockAndStop()
        val desktop = controller()
        desktop.install()
        block.close()
        assertEquals(0, installs)
        assertEquals("busy", desktop.state.message)
        assertFalse(session.installing.value)
    }

    @Test
    fun `an install asked for before a stop does not start`() {
        val before = session.stops
        session.stop()
        assertNull(session.install(before) { process })
        assertFalse(session.installing.value)
    }

    @Test
    fun `Linux files change only once a running install has ended`() {
        val running = session.install { process }
        assertSame(process, running)
        val blocked = CountDownLatch(1)
        thread { session.blockAndStop().close(); blocked.countDown() }
        waitUntil { process.inputClosed }
        assertFalse(blocked.await(200, TimeUnit.MILLISECONDS))
        process.exit(143)
        assertTrue(blocked.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun `an install is held until it has ended, whether or not its output is read`() {
        session.install { process }
        assertNull(session.install { FakeProcess() })
        process.exit(1)
        waitUntil { !session.installing.value }
        assertNotNull(session.install { FakeProcess() })
    }

    @Test
    fun `an install that prints nothing and fails has a reason`() {
        process.exit(1)
        val desktop = controller()
        desktop.install()
        assertEquals("not installed", desktop.state.message)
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
        session.start { process }
        val stopped = CountDownLatch(1)
        thread { session.blockAndStop(); stopped.countDown() }
        waitUntil { process.inputClosed }
        assertFalse(stopped.await(200, TimeUnit.MILLISECONDS))
        process.exit(0)
        assertTrue(stopped.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun `a desktop that does not stop stops the file changes, and is not killed`() {
        session.start { process }
        assertThrows(IllegalStateException::class.java) { session.blockAndStop(timeoutSeconds = 0) }
        // Killing proot would leave the Linux processes running untraced.
        assertFalse(process.destroyed)
        process.exit(0)
        waitUntil { session.run.value == DesktopRun.STOPPED }
        // The failed change does not keep the desktop blocked.
        assertEquals(DesktopSession.Start.STARTED, session.start { FakeProcess() })
    }

    @Test
    fun `no desktop starts until every change that blocked it is done`() {
        val first = session.blockAndStop()
        val second = session.blockAndStop()
        val desktop = controller()
        desktop.open()
        assertEquals(0, launches)
        assertEquals("busy", desktop.state.message)

        first.close()
        first.close()
        desktop.open()
        assertEquals(0, launches)

        second.close()
        desktop.open()
        assertEquals(1, launches)
        process.exit(0)
    }

    @Test
    fun `the session notification starts with the desktop, whatever the screen does`() {
        var notified = 0
        session.onStart = { notified++ }
        session.start { process }
        assertEquals(1, notified)
        process.exit(0)
    }

    @Test
    fun `asks for notifications before the desktop starts`() {
        var startsAtLaunch = -1
        val desktop = controller(launch = { startsAtLaunch = starts; process })
        desktop.open()
        assertEquals(1, startsAtLaunch)
        process.exit(0)
    }

    @Test
    fun `a desktop that ends at once keeps its reason`() {
        val desktop = controller(launch = {
            process.print("pagurus-desktop: the desktop's screen is not open\n")
            process.exit(1)
            process
        })
        desktop.scale(3f)
        desktop.open()
        waitUntil { desktop.state.message != null }
        assertEquals("pagurus-desktop: the desktop's screen is not open", desktop.state.message)
    }

    @Test
    fun `an end is reported even if the screen did not see it run`() {
        val desktop = controller()
        // Started and ended elsewhere, as quick as a missing package.
        session.start { process }
        process.print("pagurus-desktop: the desktop is not installed\n")
        process.exit(1)
        waitUntil { desktop.state.message != null }
        assertEquals("pagurus-desktop: the desktop is not installed", desktop.state.message)
    }

    @Test
    fun `a new screen does not repeat an old end`() {
        session.start { process }
        process.exit(1)
        waitUntil { session.run.value == DesktopRun.STOPPED }
        assertNull(controller().state.message)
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

        @Volatile var inputClosed = false

        fun print(text: String) = output.write(text.toByteArray())

        fun exit(code: Int) {
            if (done.count == 0L) return
            status = code
            output.close()
            done.countDown()
        }

        override fun getOutputStream(): OutputStream = object : OutputStream() {
            override fun write(b: Int) = Unit
            override fun close() {
                inputClosed = true
            }
        }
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
