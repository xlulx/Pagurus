package io.github.xlulx.pagurus.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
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
    val mobileShell: Boolean = true,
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
    val width = Modifier.widthIn(max = 720.dp).fillMaxWidth()
    BoxWithConstraints(modifier.fillMaxSize()) {
        // At least the pane's height, so that the launch button sits at the bottom.
        Column(
            Modifier.verticalScroll(rememberScrollState()).heightIn(min = maxHeight).padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(32.dp, Alignment.Bottom),
        ) {
            if (state.status == DesktopStatus.INSTALLED || state.status == DesktopStatus.RUNNING) {
                DesktopSettings(state, actions, width)
                Spacer(Modifier.weight(1f))
            }
            Launch(state, actions, width)
        }
    }
}

@Composable
private fun Launch(state: DesktopUiState, actions: DesktopActions, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.nav_desktop), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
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
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            val installed = state.status != DesktopStatus.NOT_INSTALLED
            val unreadable = state.status == DesktopStatus.UNREADABLE
            val installing = state.installProgress
            if (installing != null) {
                InstallProgress(installing, Modifier.weight(1f).height(LAUNCH_HEIGHT))
            } else {
                Button(
                    onClick = when {
                        unreadable -> actions.refresh
                        installed -> actions.open
                        else -> actions.install
                    },
                    enabled = state.status != null && !state.busy,
                    modifier = Modifier.weight(1f).height(LAUNCH_HEIGHT),
                    shape = RoundedCornerShape(20.dp),
                ) {
                    Icon(painterResource(R.drawable.ic_desktop_windows), contentDescription = null, modifier = Modifier.size(28.dp))
                    Spacer(Modifier.size(12.dp))
                    Text(
                        stringResource(
                            when {
                                unreadable -> R.string.desktop_check_again
                                state.loading -> R.string.desktop_loading
                                installed -> R.string.desktop_open
                                else -> R.string.desktop_install
                            },
                        ),
                        style = MaterialTheme.typography.titleLarge,
                    )
                }
            }
            if (state.status == DesktopStatus.RUNNING || installing != null) {
                OutlinedIconButton(
                    onClick = actions.stop,
                    // An install, or loading, is work of its own: busy while it runs, and stopped all the same.
                    enabled = installing != null || state.loading || !state.busy,
                    modifier = Modifier.size(LAUNCH_HEIGHT),
                    shape = RoundedCornerShape(20.dp),
                ) {
                    Icon(
                        painterResource(R.drawable.ic_stop),
                        contentDescription = stringResource(
                            if (installing != null) R.string.desktop_stop_install else R.string.desktop_stop,
                        ),
                    )
                }
            }
        }
    }
}

/** In place of the install button while it installs: filled as far as it has come. */
@Composable
private fun InstallProgress(percent: Int, modifier: Modifier) {
    val shape = RoundedCornerShape(20.dp)
    val fraction by animateFloatAsState(percent / 100f, label = "install")
    Box(
        modifier.clip(shape).background(MaterialTheme.colorScheme.surfaceVariant)
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(percent / 100f, 0f..1f) },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.align(Alignment.CenterStart).fillMaxHeight().fillMaxWidth(fraction)
                .background(MaterialTheme.colorScheme.primaryContainer),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                painterResource(R.drawable.ic_desktop_windows),
                contentDescription = null,
                modifier = Modifier.size(28.dp),
                tint = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.size(12.dp))
            Text(
                stringResource(R.string.desktop_installing, percent),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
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

private val LAUNCH_HEIGHT = 64.dp

private fun scaleLabel(scale: Float): String = if (scale % 1f == 0f) "${scale.toInt()}×" else "$scale×"
