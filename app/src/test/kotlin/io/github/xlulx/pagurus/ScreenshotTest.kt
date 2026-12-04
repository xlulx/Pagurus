package io.github.xlulx.pagurus

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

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

    @Test
    @Config(qualifiers = "w411dp-h891dp-xxhdpi")
    fun phone() {
        assumeTrue(dir != null)
        save("phone-terminal")
        compose.onNodeWithContentDescription("Chat").performClick()
        save("phone-chat")
        compose.onNodeWithContentDescription("Settings").performClick()
        save("phone-settings")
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
