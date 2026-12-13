package io.github.xlulx.pagurus

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MainActivityLayoutTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    /** The settings have tabs of their own, higher up. */
    private fun barTab(text: String): SemanticsNodeInteraction {
        val matcher = hasText(text) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        val id = compose.onAllNodes(matcher).fetchSemanticsNodes().maxBy { it.boundsInRoot.top }.id
        return compose.onNode(matcher and SemanticsMatcher("node $id") { it.id == id })
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun `phone shows one place at a time, by tab or by swipe`() {
        barTab("Terminal").assertIsSelected()

        barTab("Agent").performClick()
        compose.waitForIdle()
        barTab("Agent").assertIsSelected()
        compose.onNodeWithText("The agent runs in Linux").assertIsDisplayed()

        compose.onRoot().performTouchInput { swipeLeft() }
        compose.waitForIdle()
        barTab("Terminal").assertIsSelected()
        if (DesktopEntry.available) {
            compose.onRoot().performTouchInput { swipeLeft() }
            compose.waitForIdle()
            barTab("Desktop").assertIsSelected()
        }
        compose.onRoot().performTouchInput { swipeLeft() }
        compose.waitForIdle()
        barTab("Settings").assertIsSelected()
        compose.onNodeWithText("Material You").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land")
    fun `tablet shows chat and terminal side by side`() {
        compose.onNodeWithText("The agent runs in Linux").assertIsDisplayed()
        compose.onAllNodesWithText("Install Linux").assertCountEquals(2)

        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithText("Material You").assertIsDisplayed()
    }
}
