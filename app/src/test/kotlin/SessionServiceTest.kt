package io.github.xlulx.pagurus

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowPowerManager

@RunWith(RobolectricTestRunner::class)
class SessionServiceTest {
    @Test
    fun `the CPU stays awake exactly as long as the service runs`() {
        val service = Robolectric.buildService(SessionService::class.java).create()
        val lock = ShadowPowerManager.getLatestWakeLock()

        assertTrue(lock.isHeld)
        service.destroy()
        assertFalse(lock.isHeld)
    }
}
