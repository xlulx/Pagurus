package io.github.xlulx.pagurus.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ProcFakesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun `only unreadable paths get a fake, written and bound over the real path`() {
        val dir = File(tmp.root, "proc")
        val binds = ProcFakes.binds(dir) { it != "/proc/stat" && it != "/proc/loadavg" }

        assertEquals(
            listOf("${File(dir, "stat").path}:/proc/stat", "${File(dir, "loadavg").path}:/proc/loadavg"),
            binds,
        )
        assertTrue(File(dir, "stat").readText().startsWith("cpu "))
        assertEquals(2, dir.list()!!.size)
    }

    @Test
    fun `nothing is written when everything is readable`() {
        val dir = File(tmp.root, "proc")
        assertTrue(ProcFakes.binds(dir) { true }.isEmpty())
        assertTrue(!dir.exists())
    }

    @Test
    fun `fakes have distinct file names and end with a newline`() {
        assertEquals(ProcFakes.ALL.size, ProcFakes.ALL.map { it.fileName }.toSet().size)
        assertTrue(ProcFakes.ALL.all { it.content.endsWith("\n") && it.guestPath.startsWith("/proc/") })
    }
}
