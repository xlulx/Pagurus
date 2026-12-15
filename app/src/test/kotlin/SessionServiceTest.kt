package io.github.xlulx.pagurus

import android.app.NotificationManager
import android.content.ContextWrapper
import android.content.Intent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowPowerManager

@RunWith(RobolectricTestRunner::class)
class SessionServiceTest {
    @Test
    fun `a refused service start does not stop the session that asked`() {
        val refusing = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun startForegroundService(service: Intent?) = throw IllegalStateException("in the background")
        }
        SessionService.ensureRunning(refusing)
    }

    @Test
    fun `with notifications, the CPU stays awake as long as the service runs`() {
        val service = Robolectric.buildService(SessionService::class.java).create()
        val lock = ShadowPowerManager.getLatestWakeLock()

        assertTrue(lock.isHeld)
        service.destroy()
        assertFalse(lock.isHeld)
    }

    @Test
    fun `without notifications nothing keeps the CPU awake`() {
        val context = RuntimeEnvironment.getApplication()
        shadowOf(context.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false)
        val service = Robolectric.buildService(SessionService::class.java).create()

        assertFalse(ShadowPowerManager.getLatestWakeLock().isHeld)
        service.destroy()
    }

    @Test
    fun `runs while anything runs`() {
        assertTrue(Sessions(0, false, false, false).idle)
        assertFalse(Sessions(1, false, false, false).idle)
        assertFalse(Sessions(0, true, false, false).idle)
        assertFalse(Sessions(0, false, true, false).idle)
        assertFalse(Sessions(0, false, false, false, desktopInstalling = true).idle)
    }
}
