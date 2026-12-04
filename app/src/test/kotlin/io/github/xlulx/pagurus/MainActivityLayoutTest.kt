package io.github.xlulx.pagurus

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Starts the app on a phone-sized and a tablet-sized screen with no Linux environment installed, and checks the
 * layout: chat and terminal side by side on tablets, one pane at a time with bottom tabs on phones.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MainActivityLayoutTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun `phone shows bottom tabs, one pane at a time`() {
        // Icons only: the names are for screen readers.
        compose.onNodeWithContentDescription("Chat").assertIsDisplayed()
        compose.onNodeWithContentDescription("Settings").assertIsDisplayed()
        compose.onNodeWithText("Chat").assertDoesNotExist()
        // Opens on the terminal pane, which offers to install Linux.
        compose.onNodeWithText("Install Linux").assertIsDisplayed()

        compose.onNodeWithContentDescription("Chat").performClick()
        // Without Linux, the agent pane says it needs it first.
        compose.onNodeWithText("The agent runs in Linux").assertIsDisplayed()

        compose.onNodeWithContentDescription("Settings").performClick()
        compose.onNodeWithText("Material You").assertIsDisplayed()
        compose.onNodeWithText("Linux environment").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land")
    fun `tablet shows chat and terminal side by side`() {
        compose.onNodeWithText("The agent runs in Linux").assertIsDisplayed()
        // Both panes offer to install Linux.
        compose.onAllNodesWithText("Install Linux").assertCountEquals(2)

        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithText("Material You").assertIsDisplayed()
    }
}
