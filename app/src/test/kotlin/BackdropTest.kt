package io.github.xlulx.pagurus

import androidx.compose.ui.graphics.lerp
import io.github.xlulx.pagurus.ui.theme.BACKDROP_WAVES
import io.github.xlulx.pagurus.ui.theme.BackdropWaves
import io.github.xlulx.pagurus.ui.theme.DarkColors
import io.github.xlulx.pagurus.ui.theme.LightColors
import io.github.xlulx.pagurus.ui.theme.tinted
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackdropTest {
    @Test
    fun `dark surfaces lean towards the primary container`() {
        val tinted = tinted(DarkColors, dark = true)

        assertEquals(lerp(DarkColors.surface, DarkColors.primaryContainer, 0.10f), tinted.surface)
        assertEquals(lerp(DarkColors.surfaceContainer, DarkColors.primaryContainer, 0.12f), tinted.surfaceContainer)
    }

    @Test
    fun `light surfaces lean less, towards the primary`() {
        val tinted = tinted(LightColors, dark = false)

        assertEquals(lerp(LightColors.background, LightColors.primary, 0.06f), tinted.background)
    }

    @Test
    fun `only surfaces change`() {
        val tinted = tinted(DarkColors, dark = true)

        assertNotEquals(DarkColors.surface, tinted.surface)
        assertEquals(DarkColors.primary, tinted.primary)
        assertEquals(DarkColors.onSurface, tinted.onSurface)
        assertEquals(DarkColors.error, tinted.error)
    }

    @Test
    fun `on a phone the waves are as they were`() {
        val (w, h, a) = Triple(1080f, 2400f, 36f)
        for (i in 0 until BACKDROP_WAVES) {
            for (x in listOf(0f, 333f, 1080f)) {
                val before = h * (0.15f + i * 0.12f) - x * 0.18f + a * kotlin.math.sin((x / w * 2 * Math.PI + i * 0.9).toFloat())
                assertEquals(before, BackdropWaves.PHONE.y(i, x, w, h, a), 0.5f)
            }
        }
    }

    /** Where the lowest wave meets the right edge, as a fraction of the height. */
    private fun lowestAtRight(waves: BackdropWaves, width: Float, height: Float): Float =
        waves.y(BACKDROP_WAVES - 1, width, width, height, 0f) / height

    @Test
    fun `on a wide tablet the waves reach the lower part on the right too`() {
        val (width, height) = 2000f to 1335f
        assertTrue(lowestAtRight(BackdropWaves.PHONE, width, height) < 0.65f)
        assertTrue(lowestAtRight(BackdropWaves.TABLET, width, height) > 0.75f)
        // And none starts above the screen.
        assertTrue(BackdropWaves.TABLET.y(0, width, width, height, 0f) > 0f)
    }
}
