package io.github.xlulx.pagurus

import androidx.compose.material3.Surface
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import io.github.xlulx.pagurus.agent.ConversationStatus
import io.github.xlulx.pagurus.agent.SessionSummary
import io.github.xlulx.pagurus.ui.ConversationDrawer
import io.github.xlulx.pagurus.ui.ConversationList
import io.github.xlulx.pagurus.ui.theme.PagurusTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The side menu's rename and delete. Robolectric's default screen: with the
 * phone-sized qualifiers of the other tests, a dialog holding a text field
 * never lets the test go idle.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConversationMenuTest {
    @get:Rule val compose = createComposeRule()

    private val renamed = mutableListOf<Pair<String, String>>()
    private val deleted = mutableListOf<String>()

    private fun show() {
        val now = System.currentTimeMillis()
        val list = ConversationList(
            listOf(SessionSummary("a", "Fix the build", now), SessionSummary("b", "Set up Python", now)),
            mapOf("b" to ConversationStatus.WORKING),
        )
        compose.setContent {
            PagurusTheme {
                Surface {
                    ConversationDrawer(list, openId = "a", onNewChat = {}, onOpen = {}, onRename = { id, title -> renamed += id to title }, onDelete = { deleted += it })
                }
            }
        }
    }

    @Test
    fun `a long press renames a conversation`() {
        show()
        compose.onNodeWithText("Fix the build").performTouchInput { longClick() }
        compose.onNodeWithText("Rename").performClick()
        compose.onNodeWithText("Rename conversation").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextReplacement("Build fixes")
        compose.onNodeWithText("Save").performClick()
        assertEquals(listOf("a" to "Build fixes"), renamed)
    }

    @Test
    fun `a long press deletes a conversation after asking`() {
        show()
        compose.onNodeWithText("Fix the build").performTouchInput { longClick() }
        compose.onNodeWithText("Delete").performClick()
        compose.onNodeWithText("Delete this conversation?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertTrue(deleted.isEmpty())

        compose.onNodeWithText("Fix the build").performTouchInput { longClick() }
        compose.onNodeWithText("Delete").performClick()
        compose.onNodeWithText("Delete").performClick()
        assertEquals(listOf("a"), deleted)
    }

    @Test
    fun `a working conversation can be neither renamed nor deleted`() {
        show()
        compose.onNodeWithText("Set up Python").performTouchInput { longClick() }
        compose.onNodeWithText("Rename").assertIsNotEnabled()
        compose.onNodeWithText("Delete").assertIsNotEnabled()
    }
}
