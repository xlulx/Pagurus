package io.github.xlulx.pagurus

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import android.os.Looper
import io.github.xlulx.pagurus.agent.AgentHarness
import io.github.xlulx.pagurus.agent.ClaudeCode
import io.github.xlulx.pagurus.agent.GuestShell
import io.github.xlulx.pagurus.ui.AgentBusy
import io.github.xlulx.pagurus.ui.AgentController
import io.github.xlulx.pagurus.ui.LinuxController
import io.github.xlulx.pagurus.ui.rememberAgentController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class AgentControllerTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `an install or sign-in outlives the screen that started it`() {
        var shown by mutableStateOf(true)
        val seen = mutableListOf<AgentController>()
        compose.setContent { if (shown) seen += rememberAgentController() }
        compose.runOnIdle { shown = false }
        compose.runOnIdle { shown = true }
        compose.waitForIdle()
        assertTrue(seen.size >= 2)
        assertEquals(1, seen.distinct().size)
        assertSame(seen.first(), AgentController.get(RuntimeEnvironment.getApplication()))
    }

    @Test
    fun `a running operation is not started again, and ends on its own`() {
        val started = AtomicInteger()
        val release = CountDownLatch(1)
        val harness = object : AgentHarness by ClaudeCode {
            override fun signOut(shell: GuestShell, onLine: (String) -> Unit): Int {
                started.incrementAndGet()
                release.await(5, TimeUnit.SECONDS)
                return 0
            }
        }
        val environment = LinuxController.get(RuntimeEnvironment.getApplication()).environment
        val controller = AgentController(environment, CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate), harness) {}
        controller.signOut()
        controller.signOut()
        assertEquals(AgentBusy.SIGNING_OUT, controller.state.busy)
        release.countDown()
        val deadline = System.currentTimeMillis() + 10_000
        while (controller.state.busy != null && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertNull(controller.state.busy)
        assertEquals(1, started.get())
    }
}
