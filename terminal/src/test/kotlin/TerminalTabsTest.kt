package io.github.xlulx.pagurus.terminal

import com.termux.terminal.TerminalSession
import io.github.xlulx.pagurus.runtime.LinuxEnvironment
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TerminalTabsTest {
    private val context = RuntimeEnvironment.getApplication()
    private val started = mutableListOf<TerminalSession>()
    private var ended = 0

    private fun launch() = LinuxEnvironment.Launch(listOf("/bin/sh"), emptyMap(), "/", AutoCloseable { ended++ })

    @After
    fun cleanUp() {
        TerminalTabs.tabs.value.forEach { TerminalTabs.finished(it.session) }
    }

    @Test
    fun `a tab starts its process as it opens`() {
        TerminalTabs.startProcess = { started += it }
        val tab = TerminalTabs.open(context, launch())
        assertEquals(listOf(tab.session), started)
    }

    @Test
    fun `Linux stays in use after a tab closes, until its process has ended`() {
        TerminalTabs.startProcess = {}
        val tab = TerminalTabs.open(context, launch())
        TerminalTabs.close(tab)
        assertTrue(TerminalTabs.tabs.value.isEmpty())
        assertEquals(0, ended)
        TerminalTabs.finished(tab.session)
        assertEquals(1, ended)
        TerminalTabs.finished(tab.session)
        assertEquals(1, ended)
    }

    @Test
    fun `a process that cannot start leaves no tab and no use`() {
        TerminalTabs.startProcess = { error("no pty") }
        assertThrows(IllegalStateException::class.java) { TerminalTabs.open(context, launch()) }
        assertTrue(TerminalTabs.tabs.value.isEmpty())
        assertEquals(1, ended)
    }
}
