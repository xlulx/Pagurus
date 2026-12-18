package io.github.xlulx.pagurus

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MainActivityLayoutTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    /** The settings have tabs of their own: below the bar on a tablet, above it on a phone. */
    private fun barTab(text: String, top: Boolean = false): SemanticsNodeInteraction {
        val matcher = hasText(text) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        // Pages out of view have their tabs at an empty spot.
        val nodes = compose.onAllNodes(matcher).fetchSemanticsNodes().filter { it.boundsInRoot.width > 0f }
        val id = (if (top) nodes.minBy { it.boundsInRoot.top } else nodes.maxBy { it.boundsInRoot.top }).id
        return compose.onNode(matcher and SemanticsMatcher("node $id") { it.id == id })
    }

    private val places = listOfNotNull("Terminal", "Desktop".takeIf { DesktopEntry.available }, "Agent", "Settings")

    private fun `one place at a time, by tab or by swipe`(top: Boolean) {
        barTab("Terminal", top).assertIsSelected()
        for (place in places.drop(1)) {
            compose.onRoot().performTouchInput { swipeLeft() }
            compose.waitForIdle()
            barTab(place, top).assertIsSelected()
        }
        compose.onNodeWithText("Material You").assertIsDisplayed()

        barTab("Agent", top).performClick()
        compose.waitForIdle()
        barTab("Agent", top).assertIsSelected()
        compose.onNodeWithText("Install the Linux environment first; the agent works inside it.").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun `phone shows one place at a time, by tab or by swipe, with the bar at the bottom`() {
        `one place at a time, by tab or by swipe`(top = false)
        val bar = barTab("Terminal").fetchSemanticsNode().boundsInRoot
        assertTrue(bar.top > compose.onRoot().fetchSemanticsNode().boundsInRoot.height / 2)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land")
    fun `tablet shows one place at a time too, with a small bar at the top`() {
        `one place at a time, by tab or by swipe`(top = true)
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val first = barTab("Terminal", top = true).fetchSemanticsNode().boundsInRoot
        val last = barTab("Settings", top = true).fetchSemanticsNode().boundsInRoot
        assertTrue(first.top < root.height / 4)
        assertTrue(last.right - first.left < root.width / 2)
    }

    @Test
    @Config(qualifiers = "w800dp-h1280dp")
    fun `a tablet held upright keeps the tablet layout`() {
        barTab("Terminal", top = true).assertIsSelected()
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        assertTrue(barTab("Terminal", top = true).fetchSemanticsNode().boundsInRoot.top < root.height / 4)
    }
}
