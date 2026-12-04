package io.github.xlulx.pagurus.terminal

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.termux.terminal.TerminalColorScheme
import com.termux.terminal.TextStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalThemeTest {
    private val light = TerminalPalette.of(lightColorScheme(surface = Color(0xFFF8F9FD), onSurface = Color(0xFF2C3339), primary = Color(0xFF316483)))
    private val dark = TerminalPalette.of(darkColorScheme(surface = Color(0xFF0B0F11), onSurface = Color(0xFFDFE6EE)))

    @Test
    fun `the palette follows the app's theme`() {
        assertFalse(light.dark)
        assertTrue(dark.dark)
        assertEquals(TerminalTheme.ANSI_LIGHT, light.ansi)
        assertEquals(TerminalTheme.ANSI_DARK, dark.ansi)
    }

    @Test
    fun `termux takes the palette as is`() {
        val scheme = TerminalColorScheme()
        scheme.updateWith(TerminalTheme.properties(light))

        assertEquals(0xFFF8F9FD.toInt(), scheme.mDefaultColors[TextStyle.COLOR_INDEX_BACKGROUND])
        assertEquals(0xFF2C3339.toInt(), scheme.mDefaultColors[TextStyle.COLOR_INDEX_FOREGROUND])
        assertEquals(Color(0xFF316483).toArgb(), scheme.mDefaultColors[TextStyle.COLOR_INDEX_CURSOR])
        TerminalTheme.ANSI_LIGHT.forEachIndexed { index, rgb ->
            assertEquals(rgb or 0xFF000000.toInt(), scheme.mDefaultColors[index])
        }
    }

    @Test
    fun `the extra keys are two rows of seven`() {
        assertEquals(listOf(7, 7), ExtraKey.ROWS.map { it.size })
    }
}
