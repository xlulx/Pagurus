package io.github.xlulx.pagurus.terminal

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import com.termux.terminal.TerminalColors
import java.util.Properties

/**
 * The terminal's colours, from the app's theme (light, dark or Material You). The tab row, the screen and the extra
 * keys share [background], so the terminal reads as one block.
 */
@Immutable
data class TerminalPalette(
    val background: Color,
    val foreground: Color,
    val dimForeground: Color,
    /** Keys. */
    val key: Color,
    /** The selected tab and keys that are on (CTRL, ALT). */
    val selected: Color,
    val onSelected: Color,
    val cursor: Color,
) {
    val dark: Boolean get() = background.luminance() < 0.5f

    /** ANSI colours 0-15 for [background]: normal, then bright. They keep their hues with Material You. */
    val ansi: List<Int> get() = if (dark) TerminalTheme.ANSI_DARK else TerminalTheme.ANSI_LIGHT

    companion object {
        fun of(scheme: ColorScheme) = TerminalPalette(
            background = scheme.surface,
            foreground = scheme.onSurface,
            dimForeground = scheme.onSurfaceVariant,
            key = scheme.surfaceContainerHigh,
            selected = scheme.secondaryContainer,
            onSelected = scheme.onSecondaryContainer,
            cursor = scheme.primary,
        )
    }
}

object TerminalTheme {
    internal val ANSI_DARK = listOf(
        0x1A2025, 0xE5737B, 0x8CC48B, 0xE3BF7A, 0x5FA8D3, 0xC593E6, 0x58B7C2, 0xC5CDD3,
        0x5C6670, 0xFF959C, 0xA9DBA7, 0xF1D49B, 0x8DC8EC, 0xDCB4F4, 0x81D3DD, 0xF3F6F8,
    )

    internal val ANSI_LIGHT = listOf(
        0x24292F, 0xB3261E, 0x2E7D32, 0x8A6100, 0x1F5F8B, 0x8E3FA8, 0x00727A, 0x6E7781,
        0x57606A, 0xD0433A, 0x3E8E41, 0xA67700, 0x2F7DA8, 0xA657C2, 0x00838F, 0x8C959F,
    )

    /** What Termux's color scheme takes: foreground, background, cursor and color0..15. */
    internal fun properties(palette: TerminalPalette): Properties = Properties().apply {
        setProperty("foreground", hex(palette.foreground))
        setProperty("background", hex(palette.background))
        setProperty("cursor", hex(palette.cursor))
        palette.ansi.forEachIndexed { index, rgb -> setProperty("color$index", "#%06X".format(rgb)) }
    }

    private var applied: TerminalPalette? = null

    /**
     * Makes [palette] Termux's colours, for new sessions and the open ones (colours a program set are reset).
     * Returns whether anything changed. Main thread.
     */
    fun apply(palette: TerminalPalette, open: List<TerminalTab>): Boolean {
        if (palette == applied) return false
        TerminalColors.COLOR_SCHEME.updateWith(properties(palette))
        applied = palette
        for (tab in open) tab.session.emulator?.mColors?.reset()
        return true
    }

    private fun hex(color: Color): String = "#%06X".format(color.toArgb() and 0xFFFFFF)
}
