package io.github.xlulx.pagurus

import androidx.compose.ui.graphics.lerp
import io.github.xlulx.pagurus.ui.theme.DarkColors
import io.github.xlulx.pagurus.ui.theme.LightColors
import io.github.xlulx.pagurus.ui.theme.tinted
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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
}
