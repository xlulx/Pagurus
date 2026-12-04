package io.github.xlulx.pagurus.terminal

import com.termux.terminal.TerminalColorScheme
import com.termux.terminal.TextStyle
import org.junit.Assert.assertEquals
import org.junit.Test

class TerminalThemeTest {
    @Test
    fun `termux takes the palette as is`() {
        val scheme = TerminalColorScheme()
        scheme.updateWith(TerminalTheme.properties())

        assertEquals(0xFF0F1417.toInt(), scheme.mDefaultColors[TextStyle.COLOR_INDEX_BACKGROUND])
        assertEquals(0xFFDFE6EE.toInt(), scheme.mDefaultColors[TextStyle.COLOR_INDEX_FOREGROUND])
        assertEquals(0xFFA7CBE6.toInt(), scheme.mDefaultColors[TextStyle.COLOR_INDEX_CURSOR])
        TerminalTheme.ANSI.forEachIndexed { index, rgb ->
            assertEquals(rgb or 0xFF000000.toInt(), scheme.mDefaultColors[index])
        }
    }

    @Test
    fun `the extra keys are two rows of seven`() {
        assertEquals(listOf(7, 7), ExtraKey.ROWS.map { it.size })
    }
}
