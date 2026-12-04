package io.github.xlulx.pagurus.terminal

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.termux.terminal.TerminalColors
import java.util.Properties

/**
 * The terminal's colours: always dark (in the light theme too), from the app's dark palette (seed #2F7DA8). The tab
 * row, the screen and the extra keys share [background], so the terminal reads as one block.
 */
object TerminalTheme {
    val background = Color(0xFF0F1417)
    val foreground = Color(0xFFDFE6EE)
    val dimForeground = Color(0xFFA5ACB3)
    /** Keys and the selected tab. */
    val key = Color(0xFF1A2025)
    val selectedTab = Color(0xFF32566E)
    val onSelectedTab = Color(0xFFC9E7FF)
    val accent = Color(0xFFA7CBE6)

    /** ANSI colours 0-15, tuned for [background]: normal, then bright. */
    internal val ANSI = listOf(
        0x1A2025, 0xE5737B, 0x8CC48B, 0xE3BF7A, 0x5FA8D3, 0xC593E6, 0x58B7C2, 0xC5CDD3,
        0x5C6670, 0xFF959C, 0xA9DBA7, 0xF1D49B, 0x8DC8EC, 0xDCB4F4, 0x81D3DD, 0xF3F6F8,
    )

    /** What Termux's color scheme takes: foreground, background, cursor and color0..15. */
    internal fun properties(): Properties = Properties().apply {
        setProperty("foreground", hex(foreground))
        setProperty("background", hex(background))
        setProperty("cursor", hex(accent))
        ANSI.forEachIndexed { index, rgb -> setProperty("color$index", "#%06X".format(rgb)) }
    }

    private var applied = false

    /** Sets Termux's colours for new sessions; once per process. Main thread. */
    fun apply() {
        if (applied) return
        TerminalColors.COLOR_SCHEME.updateWith(properties())
        applied = true
    }

    private fun hex(color: Color): String = "#%06X".format(color.toArgb() and 0xFFFFFF)
}
