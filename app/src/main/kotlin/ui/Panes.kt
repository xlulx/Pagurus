package io.github.xlulx.pagurus.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.xlulx.pagurus.R
import io.github.xlulx.pagurus.terminal.TerminalScreen

@Composable
fun TerminalPane(
    linux: LinuxController,
    settings: AppSettings,
    onNewTab: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (linux.state.installedVersion == null) {
        InstallLinux(linux, modifier)
    } else {
        TerminalScreen(
            onNewTab = onNewTab,
            fontSize = settings.terminalFontSize,
            onFontSize = settings::updateTerminalFontSize,
            modifier = modifier,
        )
    }
}

@Composable
fun DesktopRoute(linux: LinuxController, desktop: DesktopController, modifier: Modifier = Modifier) {
    if (linux.state.installedVersion == null) {
        InstallLinux(linux, modifier)
    } else {
        // Not while Linux files change.
        val busy = desktop.state.busy || linux.state.busy != null
        DesktopPane(desktop.state.copy(busy = busy), desktop.actions, modifier)
    }
}

@Composable
private fun InstallLinux(linux: LinuxController, modifier: Modifier) {
    Box(modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
        Card(Modifier.widthIn(max = 480.dp)) {
            Box(Modifier.padding(16.dp)) {
                LinuxSection(linux.state, linux.actions)
            }
        }
    }
}

@Composable
fun SplitPanes(
    start: @Composable (Modifier) -> Unit,
    end: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
) {
    var fraction by rememberSaveable { mutableFloatStateOf(0.4f) }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val total = with(LocalDensity.current) { maxWidth.toPx() }
        val drag = rememberDraggableState { delta -> fraction = (fraction + delta / total).coerceIn(0.25f, 0.75f) }
        Row(Modifier.fillMaxSize()) {
            start(Modifier.weight(fraction).fillMaxHeight())
            Box(
                Modifier
                    .width(12.dp)
                    .fillMaxHeight()
                    .draggable(drag, Orientation.Horizontal),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .width(4.dp)
                        .height(48.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(MaterialTheme.colorScheme.outlineVariant),
                )
            }
            end(Modifier.weight(1f - fraction).fillMaxHeight())
        }
    }
}
