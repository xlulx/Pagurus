package io.github.xlulx.pagurus.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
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

/** The app's background: a glow at the top and faint waves. */
@Composable
fun Backdrop(modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Canvas(modifier.fillMaxSize()) {
        drawRect(colors.surface)
        drawRect(Brush.verticalGradient(0f to colors.primary.copy(alpha = 0.16f), 0.45f to Color.Transparent))
        val step = 8.dp.toPx()
        val amplitude = 14.dp.toPx()
        for (i in 0 until WAVES) {
            val base = size.height * (0.15f + i * 0.12f)
            val path = Path().apply { moveTo(0f, base) }
            var x = 0f
            while (x <= size.width) {
                path.lineTo(x, base - x * 0.18f + amplitude * sin((x / size.width * 2 * PI + i * 0.9).toFloat()))
                x += step
            }
            drawPath(path, colors.primary.copy(alpha = 0.16f), style = Stroke(1.dp.toPx()))
        }
    }
}

private const val WAVES = 7
