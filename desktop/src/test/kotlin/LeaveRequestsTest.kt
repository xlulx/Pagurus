package io.github.xlulx.pagurus.desktop

import io.github.xlulx.pagurus.runtime.DesktopBridge
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LeaveRequestsTest {
    private val dir = Files.createTempDirectory("run").toFile()
    private var left = 0
    private val requests = LeaveRequests(dir) { left++ }

    @Test
    fun aRequestLeavesOnce() {
        File(dir, DesktopBridge.LEAVE).createNewFile()
        requests.take()
        requests.take()
        assertEquals(1, left)
        assertFalse(File(dir, DesktopBridge.LEAVE).exists())
    }

    @Test
    fun noRequestStays() {
        requests.take()
        assertEquals(0, left)
    }

    @Test
    fun aRequestFromBeforeIsDropped() {
        File(dir, DesktopBridge.LEAVE).createNewFile()
        requests.start()
        requests.stop()
        requests.take()
        assertEquals(0, left)
    }
}
