package io.github.xlulx.pagurus.runtime

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopBridgeTest {
    @Test
    fun `the runtime folder is in the app's files`() {
        assertEquals(File("/data/files/desktop/run"), DesktopBridge.runtimeDir(File("/data/files")))
    }

    @Test
    fun `a running desktop is bound and named for Wayland clients`() {
        val dir = File("/data/files/desktop/run")
        assertEquals(listOf("/data/files/desktop/run:/run/user/1000"), DesktopBridge.binds(dir))
        assertEquals(
            mapOf("XDG_RUNTIME_DIR" to "/run/user/1000", "WAYLAND_DISPLAY" to "wayland-0"),
            DesktopBridge.guestEnv(dir),
        )
    }

    @Test
    fun `without a desktop nothing changes`() {
        assertTrue(DesktopBridge.binds(null).isEmpty())
        assertTrue(DesktopBridge.guestEnv(null).isEmpty())
    }
}
