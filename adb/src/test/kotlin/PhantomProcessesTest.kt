package io.github.xlulx.pagurus.adb

import io.github.xlulx.pagurus.adb.PhantomProcesses.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhantomProcessesTest {
    @Test
    fun `no limit before Android 12`() {
        assertEquals(Status.NOT_APPLICABLE, PhantomProcesses.status(30, null))
    }

    @Test
    fun `the monitor setting decides from Android 12 on`() {
        assertEquals(Status.ACTIVE, PhantomProcesses.status(31, null))
        assertEquals(Status.ACTIVE, PhantomProcesses.status(34, "true"))
        assertEquals(Status.DISABLED, PhantomProcesses.status(33, "false"))
        assertEquals(Status.DISABLED, PhantomProcesses.status(35, " FALSE "))
    }

    @Test
    fun `developer option exists from Android 14`() {
        assertFalse(PhantomProcesses.hasDeveloperOption(33))
        assertTrue(PhantomProcesses.hasDeveloperOption(34))
    }
}
