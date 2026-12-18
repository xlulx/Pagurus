package io.github.xlulx.pagurus

import io.github.xlulx.pagurus.agent.AgentStatus
import io.github.xlulx.pagurus.ui.AgentBusy
import io.github.xlulx.pagurus.ui.AgentUiState
import io.github.xlulx.pagurus.ui.Busy
import io.github.xlulx.pagurus.ui.agentInstallPercent
import io.github.xlulx.pagurus.ui.linuxInstallPercent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InstallProgressTest {
    @Test
    fun `Linux's install is one figure, the download then the unpacking`() {
        assertEquals(0, linuxInstallPercent(Busy.Checking))
        assertEquals(35, linuxInstallPercent(Busy.Downloading(50, 100)))
        assertEquals(70, linuxInstallPercent(Busy.Downloading(100, 100)))
        assertEquals(70, linuxInstallPercent(Busy.Unpacking(1000, 0, 100)))
        assertEquals(85, linuxInstallPercent(Busy.Unpacking(5000, 50, 100)))
        // Not 100 until Linux is there.
        assertEquals(99, linuxInstallPercent(Busy.Unpacking(9000, 100, 100)))
    }

    @Test
    fun `other Linux work has no install figure`() {
        assertNull(linuxInstallPercent(null))
        assertNull(linuxInstallPercent(Busy.Running))
        assertNull(linuxInstallPercent(Busy.Removing))
    }

    @Test
    fun `the agent's install follows its download against the installer's size`() {
        val installing = AgentUiState(AgentStatus.NOT_INSTALLED, AgentBusy.INSTALLING)
        assertNull(agentInstallPercent(installing))
        assertNull(agentInstallPercent(installing.copy(downloaded = 50)))
        assertEquals(50, agentInstallPercent(installing.copy(downloaded = 50, downloadTotal = 100)))
        assertEquals(99, agentInstallPercent(installing.copy(downloaded = 120, downloadTotal = 100)))
    }
}
