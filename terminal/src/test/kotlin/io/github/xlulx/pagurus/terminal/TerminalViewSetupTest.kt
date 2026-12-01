package io.github.xlulx.pagurus.terminal

import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

/**
 * Sets up the terminal view the way the screen does. The first version
 * crashed here on a device (setTypeface before setTextSize).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TerminalViewSetupTest {
    private val context = RuntimeEnvironment.getApplication()

    private val client = PagurusViewClient(
        context = context,
        readCtrl = { false },
        readAlt = { false },
        clearModifiers = {},
        onShortcut = {},
        onZoom = {},
    )

    /** A session client that does nothing; the session never starts a process here. */
    private val sessionClient = Proxy.newProxyInstance(
        TerminalSessionClient::class.java.classLoader, arrayOf(TerminalSessionClient::class.java),
    ) { _, _, _ -> null } as TerminalSessionClient

    @Test
    fun `the view can be created, attached, resized and redrawn`() {
        val view = createTerminalView(context, client, textSizePx = 36)
        val session = TerminalSession("/bin/sh", "/", arrayOf("sh"), arrayOf(), 100, sessionClient)

        view.attachSession(session)
        view.setTextSize(48)
        view.onScreenUpdated()

        assertSame(session, view.currentSession)
    }
}
