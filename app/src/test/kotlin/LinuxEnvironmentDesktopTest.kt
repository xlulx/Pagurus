package io.github.xlulx.pagurus

import androidx.test.core.app.ApplicationProvider
import io.github.xlulx.pagurus.runtime.LinuxEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class LinuxEnvironmentDesktopTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>().apply {
        applicationInfo.nativeLibraryDir = "/data/lib"
    }
    private val environment = LinuxEnvironment(context, desktopRuntimeDir = { File("/data/desktop/run") })
    private val bind = "/data/desktop/run:/run/user/1000"

    @Test
    fun `terminals and the desktop's programs reach the running desktop`() {
        for (proot in listOf(environment.command(terminal = true), environment.command(desktop = true))) {
            assertTrue(bind in proot.binds)
            assertEquals("/run/user/1000", proot.guestEnv["XDG_RUNTIME_DIR"])
        }
    }

    @Test
    fun `other programs do not`() {
        val proot = environment.command()
        assertFalse(bind in proot.binds)
        assertFalse("XDG_RUNTIME_DIR" in proot.guestEnv)
    }
}
