package io.github.xlulx.pagurus.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import io.github.xlulx.pagurus.R
import io.github.xlulx.pagurus.terminal.TerminalScreen

@Composable
fun TerminalPane(
    linux: LinuxController,
    settings: AppSettings,
    onNewTab: () -> Unit,
    modifier: Modifier = Modifier,
    shown: Boolean = true,
) {
    if (linux.state.installedVersion == null) {
        LaunchPage(modifier) { InstallLinux(stringResource(R.string.nav_terminal), linux.state, linux.actions, it) }
    } else {
        TerminalScreen(
            onNewTab = onNewTab,
            fontSize = settings.terminalFontSize,
            onFontSize = settings::updateTerminalFontSize,
            modifier = modifier,
            shown = shown,
        )
    }
}

@Composable
fun DesktopRoute(linux: LinuxController, desktop: DesktopController, modifier: Modifier = Modifier) {
    if (linux.state.installedVersion == null) {
        LaunchPage(modifier) { InstallLinux(stringResource(R.string.nav_desktop), linux.state, linux.actions, it) }
    } else {
        // Not while Linux files change.
        val busy = desktop.state.busy || linux.state.busy != null
        DesktopPane(desktop.state.copy(busy = busy), desktop.actions, modifier)
    }
}

/** Every place needs Linux first: each says so under its own [title]. */
@Composable
fun InstallLinux(
    title: String,
    linux: LinuxUiState,
    actions: LinuxActions,
    modifier: Modifier = Modifier,
    body: String = stringResource(R.string.env_install_hint),
) {
    val percent = linuxInstallPercent(linux.busy)
    LaunchPanel(
        title = title,
        button = LaunchButton(stringResource(R.string.env_install), R.drawable.ic_download, actions.install, enabled = linux.busy == null),
        modifier = modifier,
        progress = percent?.let { LaunchProgress(stringResource(R.string.install_progress, it), it, R.drawable.ic_download) },
        stop = percent?.let { LaunchStop(stringResource(R.string.install_stop), actions.stopInstall, enabled = !linux.stopping) },
    ) {
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (linux.busy == null) {
            TextButton(onClick = actions.installFromFile) { Text(stringResource(R.string.env_install_file)) }
            // How the last try ended, as Settings shows it.
            if (linux.output.isNotEmpty()) {
                Text(linux.output, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
