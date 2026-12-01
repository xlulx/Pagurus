package io.github.xlulx.pagurus.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

/**
 * The app's colours: a Material 3 tonal-spot scheme from the
 * sea blue seed #2F7DA8, light and dark. [materialYou] uses the wallpaper's
 * colours instead, where Android has them (12+).
 */
@Composable
fun PagurusTheme(materialYou: Boolean = false, content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val colors = when {
        materialYou && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        dark -> DarkColors
        else -> LightColors
    }
    MaterialTheme(colorScheme = colors, content = content)
}

/** Whether this device can use [PagurusTheme]'s Material You colours. */
val materialYouAvailable: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

// Generated with Material Color Utilities (tonal spot, seed #2F7DA8).
internal val LightColors = lightColorScheme(
    primary = Color(0xFF316483),
    onPrimary = Color(0xFFF5F9FF),
    primaryContainer = Color(0xFFA9DAFE),
    onPrimaryContainer = Color(0xFF154E6C),
    inversePrimary = Color(0xFFA9DAFE),
    secondary = Color(0xFF50616F),
    onSecondary = Color(0xFFF5F9FF),
    secondaryContainer = Color(0xFFD2E5F5),
    onSecondaryContainer = Color(0xFF425461),
    tertiary = Color(0xFF565C85),
    onTertiary = Color(0xFFFAF8FF),
    tertiaryContainer = Color(0xFFC9CFFE),
    onTertiaryContainer = Color(0xFF3F456C),
    background = Color(0xFFF8F9FD),
    onBackground = Color(0xFF2C3339),
    surface = Color(0xFFF8F9FD),
    onSurface = Color(0xFF2C3339),
    surfaceVariant = Color(0xFFDCE3EB),
    onSurfaceVariant = Color(0xFF596066),
    inverseSurface = Color(0xFF0B0F11),
    inverseOnSurface = Color(0xFF9A9DA1),
    error = Color(0xFFA83836),
    onError = Color(0xFFFFF7F6),
    errorContainer = Color(0xFFFA746F),
    onErrorContainer = Color(0xFF6E0A12),
    outline = Color(0xFF747C82),
    outlineVariant = Color(0xFFACB3BA),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF0F4F9),
    surfaceContainer = Color(0xFFEAEEF4),
    surfaceContainerHigh = Color(0xFFE3E9EF),
    surfaceContainerHighest = Color(0xFFDCE3EB),
)

internal val DarkColors = darkColorScheme(
    primary = Color(0xFFA7CBE6),
    onPrimary = Color(0xFF1E445A),
    primaryContainer = Color(0xFF32566E),
    onPrimaryContainer = Color(0xFFC9E7FF),
    inversePrimary = Color(0xFF3F637B),
    secondary = Color(0xFFB6C9D8),
    onSecondary = Color(0xFF31424F),
    secondaryContainer = Color(0xFF2C3D4A),
    onSecondaryContainer = Color(0xFFAFC2D1),
    tertiary = Color(0xFFDBDDFF),
    onTertiary = Color(0xFF474D75),
    tertiaryContainer = Color(0xFFC9CFFE),
    onTertiaryContainer = Color(0xFF3F456C),
    background = Color(0xFF0B0F11),
    onBackground = Color(0xFFDFE6EE),
    surface = Color(0xFF0B0F11),
    onSurface = Color(0xFFDFE6EE),
    surfaceVariant = Color(0xFF20272C),
    onSurfaceVariant = Color(0xFFA5ACB3),
    inverseSurface = Color(0xFFF8F9FD),
    inverseOnSurface = Color(0xFF525559),
    error = Color(0xFFFA746F),
    onError = Color(0xFF490006),
    errorContainer = Color(0xFF871F21),
    onErrorContainer = Color(0xFFFF9993),
    outline = Color(0xFF6F767D),
    outlineVariant = Color(0xFF42494F),
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = Color(0xFF0F1417),
    surfaceContainer = Color(0xFF151A1E),
    surfaceContainerHigh = Color(0xFF1A2025),
    surfaceContainerHighest = Color(0xFF20272C),
)
