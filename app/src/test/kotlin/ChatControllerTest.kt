package io.github.xlulx.pagurus

import androidx.test.core.app.ApplicationProvider
import io.github.xlulx.pagurus.agent.PermissionMode
import io.github.xlulx.pagurus.ui.ChatController
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatControllerTest {
    @Test
    fun `each choice shows at once and the next one builds on it`() {
        val chat = ChatController.get(ApplicationProvider.getApplicationContext())
        // The sheet changes what it is shown, so a choice the screen missed would undo the one before.
        chat.actions.setOptions(chat.options.copy(model = "opus"))
        assertEquals("opus", chat.options.model)
        chat.actions.setOptions(chat.options.copy(effort = "low"))
        assertEquals("opus", chat.options.model)
        assertEquals("low", chat.options.effort)
        chat.actions.setOptions(chat.options.copy(permissionMode = PermissionMode.PLAN))
        assertEquals(PermissionMode.PLAN, chat.options.permissionMode)
        assertEquals("opus", chat.options.model)
        assertEquals("low", chat.options.effort)
    }
}
