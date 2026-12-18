package io.github.xlulx.pagurus.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.github.xlulx.pagurus.R

/** [UNREADABLE]: Linux did not say whether it is installed. */
enum class DesktopStatus { NOT_INSTALLED, INSTALLED, RUNNING, UNREADABLE }

/** [status] null: not known yet. [scale] null: fitted to the screen. */
data class DesktopUiState(
    val status: DesktopStatus? = null,
    val scale: Float? = null,
    val busy: Boolean = false,
    val message: String? = null,
    /** While it installs, 0 to 100. */
    val installProgress: Int? = null,
    /** Plasma's mobile shell, rather than its desktop one. */
    val mobileShell: Boolean = false,
    /** Started, its screen opens once its shell is up. */
    val loading: Boolean = false,
)

class DesktopActions(
    val install: () -> Unit = {},
    val open: () -> Unit = {},
    val refresh: () -> Unit = {},
    val openCompositor: () -> Unit = {},
    val stop: () -> Unit = {},
    val scale: (Float?) -> Unit = {},
    val reset: () -> Unit = {},
)

val DESKTOP_SCALES = listOf(null, 1f, 1.5f, 2f, 2.5f, 3f)

@Composable
fun DesktopPane(state: DesktopUiState, actions: DesktopActions, modifier: Modifier = Modifier) {
    val installed = state.status == DesktopStatus.INSTALLED || state.status == DesktopStatus.RUNNING
    LaunchPage(modifier, above = if (installed) { width -> DesktopSettings(state, actions, width) } else null) { width ->
        Launch(state, actions, width)
    }
}

@Composable
private fun Launch(state: DesktopUiState, actions: DesktopActions, modifier: Modifier) {
    val installed = state.status != DesktopStatus.NOT_INSTALLED
    val unreadable = state.status == DesktopStatus.UNREADABLE
    val installing = state.installProgress
    LaunchPanel(
        title = stringResource(R.string.nav_desktop),
        button = LaunchButton(
            stringResource(
                when {
                    unreadable -> R.string.desktop_check_again
                    state.loading -> R.string.desktop_loading
                    installed -> R.string.desktop_open
                    else -> R.string.desktop_install
                },
            ),
            R.drawable.ic_desktop_windows,
            onClick = when {
                unreadable -> actions.refresh
                installed -> actions.open
                else -> actions.install
            },
            enabled = state.status != null && !state.busy,
        ),
        modifier = modifier,
        progress = installing?.let { LaunchProgress(stringResource(R.string.install_progress, it), it, R.drawable.ic_desktop_windows) },
        stop = if (state.status == DesktopStatus.RUNNING || installing != null) {
            LaunchStop(
                stringResource(if (installing != null) R.string.install_stop else R.string.desktop_stop),
                actions.stop,
                // An install, or loading, is work of its own: busy while it runs, and stopped all the same.
                enabled = installing != null || state.loading || !state.busy,
            )
        } else {
            null
        },
    ) {
        Text(
            stringResource(
                when (state.status) {
                    null -> R.string.desktop_checking
                    DesktopStatus.NOT_INSTALLED -> R.string.desktop_not_installed
                    DesktopStatus.INSTALLED -> R.string.desktop_stopped
                    DesktopStatus.RUNNING -> R.string.desktop_running
                    DesktopStatus.UNREADABLE -> R.string.desktop_unreadable
                },
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        state.message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        if (state.status != DesktopStatus.RUNNING) {
            TextButton(onClick = actions.openCompositor, enabled = !state.busy) {
                Text(stringResource(R.string.desktop_open_compositor))
            }
        }
    }
}

@Composable
private fun DesktopSettings(state: DesktopUiState, actions: DesktopActions, modifier: Modifier) {
    Section(stringResource(R.string.desktop_settings), modifier) {
        Text(stringResource(R.string.desktop_scale), style = MaterialTheme.typography.bodyLarge)
        Text(stringResource(R.string.desktop_scale_hint), style = MaterialTheme.typography.bodySmall)
        SegmentedTabs(
            DESKTOP_SCALES.map { Segment(it?.let(::scaleLabel) ?: stringResource(R.string.desktop_scale_auto)) },
            DESKTOP_SCALES.indexOf(state.scale).coerceAtLeast(0),
            onSelect = { if (!state.busy) actions.scale(DESKTOP_SCALES[it]) },
        )
        Text(stringResource(R.string.desktop_reset), style = MaterialTheme.typography.bodyLarge)
        Text(stringResource(R.string.desktop_reset_hint), style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = actions.reset, enabled = !state.busy) { Text(stringResource(R.string.desktop_reset_action)) }
    }
}

private fun scaleLabel(scale: Float): String = if (scale % 1f == 0f) "${scale.toInt()}×" else "$scale×"
