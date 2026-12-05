package io.github.xlulx.pagurus

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Saves screenshots of the main screens to $PAGURUS_SCREENSHOTS (a directory) for design reviews. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenshotTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private val dir = System.getenv("PAGURUS_SCREENSHOTS")?.takeIf { it.isNotEmpty() }?.let(::File)

    private fun save(name: String) {
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** The tab labelled [text]: in the bottom bar, or else the highest one (the settings tabs). */
    private fun tab(text: String, bar: Boolean): SemanticsNodeInteraction {
        val matcher = hasText(text) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        val nodes = compose.onAllNodes(matcher).fetchSemanticsNodes()
        val id = (if (bar) nodes.maxBy { it.boundsInRoot.top } else nodes.minBy { it.boundsInRoot.top }).id
        return compose.onNode(matcher and SemanticsMatcher("node $id") { it.id == id })
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-xxhdpi")
    fun phone() {
        assumeTrue(dir != null)
        save("phone-terminal")
        tab("Agent", bar = true).performClick()
        compose.waitForIdle()
        save("phone-chat")
        tab("Settings", bar = true).performClick()
        compose.waitForIdle()
        save("phone-settings")
        tab("Linux environment", bar = false).performClick()
        save("phone-settings-linux")
        tab("Agent", bar = false).performClick()
        save("phone-settings-agent")
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-night-xxhdpi")
    fun phoneDark() {
        assumeTrue(dir != null)
        save("phone-terminal-dark")
        tab("Settings", bar = true).performClick()
        compose.waitForIdle()
        save("phone-settings-dark")
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-xhdpi")
    fun tablet() {
        assumeTrue(dir != null)
        save("tablet-workspace")
        compose.onNodeWithText("Settings").performClick()
        save("tablet-settings")
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-night-xhdpi")
    fun tabletDark() {
        assumeTrue(dir != null)
        save("tablet-workspace-dark")
    }
}
