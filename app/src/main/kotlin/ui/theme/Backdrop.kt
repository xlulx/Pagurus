package io.github.xlulx.pagurus.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin

/** Surfaces pulled a little towards the theme's blue. */
internal fun tinted(colors: ColorScheme, dark: Boolean): ColorScheme {
    val tint = if (dark) colors.primaryContainer else colors.primary
    val amount = if (dark) 0.10f else 0.06f
    fun mix(color: Color, k: Float = amount) = lerp(color, tint, k)
    return colors.copy(
        background = mix(colors.background),
        surface = mix(colors.surface),
        surfaceContainerLow = mix(colors.surfaceContainerLow),
        surfaceContainer = mix(colors.surfaceContainer, amount * 1.2f),
        surfaceContainerHigh = mix(colors.surfaceContainerHigh, amount * 1.2f),
        surfaceContainerHighest = mix(colors.surfaceContainerHighest, amount * 1.2f),
    )
}

/**
 * Where the waves lie, in fractions of the screen: the first at [top] of the height, the next each [gap] lower, each
 * rising [riseOfWidth] of the width plus [riseOfHeight] of the height from left to right, over [periods] swells.
 */
@Immutable
data class BackdropWaves(val top: Float, val gap: Float, val riseOfWidth: Float, val riseOfHeight: Float, val periods: Float) {
    companion object {
        val PHONE = BackdropWaves(top = 0.15f, gap = 0.12f, riseOfWidth = 0.18f, riseOfHeight = 0f, periods = 1f)

        /** Across a wide screen the phone's slope would lift the waves out of the lower half. */
        val TABLET = BackdropWaves(top = 0.12f, gap = 0.13f, riseOfWidth = 0f, riseOfHeight = 0.083f, periods = 1.5f)
    }

    /** Wave [i]'s height at [x], on a [width] by [height] screen. */
    fun y(i: Int, x: Float, width: Float, height: Float, amplitude: Float): Float {
        val along = x / width
        val rise = width * riseOfWidth + height * riseOfHeight
        return height * (top + i * gap) - along * rise + amplitude * sin((along * 2 * PI * periods + i * 0.9).toFloat())
    }
}

/** The app's background: a glow at the top and faint waves. */
@Composable
fun Backdrop(modifier: Modifier = Modifier, waves: BackdropWaves = BackdropWaves.PHONE) {
    val colors = MaterialTheme.colorScheme
    Canvas(modifier.fillMaxSize()) {
        drawRect(colors.surface)
        drawRect(Brush.verticalGradient(0f to colors.primary.copy(alpha = 0.16f), 0.45f to Color.Transparent))
        val step = 8.dp.toPx()
        val amplitude = 14.dp.toPx()
        for (i in 0 until BACKDROP_WAVES) {
            val path = Path().apply { moveTo(0f, size.height * (waves.top + i * waves.gap)) }
            var x = 0f
            while (x <= size.width) {
                path.lineTo(x, waves.y(i, x, size.width, size.height, amplitude))
                x += step
            }
            drawPath(path, colors.primary.copy(alpha = 0.16f), style = Stroke(1.dp.toPx()))
        }
    }
}

const val BACKDROP_WAVES = 7
