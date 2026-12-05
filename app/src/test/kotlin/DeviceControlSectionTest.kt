package io.github.xlulx.pagurus

import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.xlulx.pagurus.ui.DeviceControlActions
import io.github.xlulx.pagurus.ui.DeviceControlSection
import io.github.xlulx.pagurus.ui.DeviceControlState
import io.github.xlulx.pagurus.ui.DeviceControlUi
import io.github.xlulx.pagurus.ui.DeviceMessage
import io.github.xlulx.pagurus.ui.theme.PagurusTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DeviceControlSectionTest {
    @get:Rule val compose = createComposeRule()

    private fun show(ui: () -> DeviceControlUi, actions: DeviceControlActions = DeviceControlActions()) {
        compose.setContent { PagurusTheme { Surface { DeviceControlSection(ui(), actions) } } }
    }

    @Test
    fun `before Android 11 there is no switch`() {
        show({ DeviceControlUi(supported = false) })
        compose.onNodeWithText("Needs Android 11 or later.").assertExists()
        compose.onNode(isToggleable()).assertDoesNotExist()
    }

    @Test
    fun `without notifications the switch stays off and says why`() {
        var ui by mutableStateOf(DeviceControlUi(supported = true))
        show({ ui }, DeviceControlActions(onEnabled = { ui = ui.copy(notificationsBlocked = true) }))
        compose.onNode(isToggleable()).performClick()
        compose.onNode(isToggleable()).assertIsOff()
        compose.onNodeWithText("Pagurus needs to show notifications", substring = true).assertExists()
        compose.onNodeWithText("Pair").assertDoesNotExist()
    }

    @Test
    fun `on and not paired offers pairing`() {
        var paired = 0
        show({ DeviceControlUi(DeviceControlState(enabled = true), supported = true) }, DeviceControlActions(onPair = { paired++ }))
        compose.onNodeWithText("Not paired yet", substring = true).assertExists()
        compose.onNodeWithText("Pair").performClick()
        assertEquals(1, paired)
        compose.onNodeWithText("Test connection").assertDoesNotExist()
    }

    @Test
    fun `on and paired tests the connection and can forget it`() {
        var tested = 0
        var forgot = 0
        var state by mutableStateOf(DeviceControlState(enabled = true, paired = true))
        show(
            { DeviceControlUi(state, supported = true, xiaomi = true) },
            DeviceControlActions(onTest = { tested++ }, onForget = { forgot++ }),
        )
        compose.onNodeWithText("Paired with this device.").assertExists()
        compose.onNodeWithText("USB debugging (Security settings)", substring = true).assertExists()
        compose.onNodeWithText("Test connection").performClick()
        compose.onNodeWithText("Forget pairing").performClick()
        assertEquals(1, tested)
        assertEquals(1, forgot)

        state = state.copy(message = DeviceMessage.Connected(212))
        compose.onNodeWithText("Connected: Android lists 212 packages.").assertExists()
        state = state.copy(message = DeviceMessage.WirelessDebuggingOff)
        compose.onNodeWithText("Open Developer options").assertExists()
    }
}
