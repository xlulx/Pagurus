package io.github.xlulx.pagurus

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.xlulx.pagurus.runtime.NativeInfo
import io.github.xlulx.pagurus.terminal.R as TerminalR
import io.github.xlulx.pagurus.terminal.TerminalTabs
import io.github.xlulx.pagurus.ui.AgentRoute
import io.github.xlulx.pagurus.ui.AppSettings
import io.github.xlulx.pagurus.ui.BottomBar
import io.github.xlulx.pagurus.ui.DesktopRoute
import io.github.xlulx.pagurus.ui.DesktopSession
import io.github.xlulx.pagurus.ui.LinuxController
import io.github.xlulx.pagurus.ui.ReleaseFocusOnPageChange
import io.github.xlulx.pagurus.ui.Segment
import io.github.xlulx.pagurus.ui.SettingsRoute
import io.github.xlulx.pagurus.ui.SplitPanes
import io.github.xlulx.pagurus.ui.TerminalPane
import io.github.xlulx.pagurus.ui.pagerPageFocus
import io.github.xlulx.pagurus.ui.rememberAgentController
import io.github.xlulx.pagurus.ui.rememberDesktopController
import io.github.xlulx.pagurus.ui.rememberDiagnostics
import io.github.xlulx.pagurus.ui.rememberLinuxController
import io.github.xlulx.pagurus.ui.theme.Backdrop
import io.github.xlulx.pagurus.ui.theme.PagurusTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = applicationContext
        DesktopSession.shared.onStart = { SessionService.ensureRunning(app) }
        setContent {
            val context = LocalContext.current
            val settings = remember { AppSettings(context) }
            PagurusTheme(materialYou = settings.materialYou) {
                PagurusApp(settings)
            }
        }
    }
}

/** On wide screens CHAT and TERMINAL are one place, side by side. */
private enum class Destination { CHAT, TERMINAL, DESKTOP, SETTINGS }

/** `pagurus-desktop` in a terminal, which then stays open. */
private val INSTALL_DESKTOP = listOf("/bin/bash", "--login", "-c", "pagurus-desktop install --yes; exec bash --login")

/** Material's "expanded" width class. */
private val SIDE_BY_SIDE_MIN_WIDTH = 840.dp

@Composable
private fun PagurusApp(settings: AppSettings) {
    val context = LocalContext.current
    val linux = rememberLinuxController()
    val agent = rememberAgentController()
    val diagnostics = rememberDiagnostics(linux.environment) { agent.state.status }
    val desktop = rememberDesktopController()
    LaunchedEffect(linux.state.installedVersion) { agent.refresh() }
    var destination by rememberSaveable { mutableStateOf(Destination.TERMINAL) }
    val linuxBusy = linux.state.busy != null
    LaunchedEffect(destination, linux.state.installedVersion, linuxBusy) {
        when {
            // A reset or restore may take the desktop away while its version stays the same.
            linuxBusy -> desktop.forgetStatus()
            destination == Destination.DESKTOP && linux.state.installedVersion != null -> desktop.refresh()
        }
    }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        SessionService.refresh(context)
    }
    val windowWidth = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
    val wide = windowWidth >= SIDE_BY_SIDE_MIN_WIDTH

    val resources = LocalResources.current

    fun askForNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            // The session notification is how Android lets the app keep shells running.
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    fun newTab(shell: List<String>? = null) {
        if (linux.state.installedVersion == null) return
        askForNotifications()
        try {
            val launch = if (shell == null) linux.environment.terminalLaunch() else linux.environment.terminalLaunch(shell)
            TerminalTabs.open(context, launch)
        } catch (e: Exception) {
            // For example while Linux is busy with an update, or no terminal process could start.
            val reason = e.message ?: e.javaClass.simpleName
            Toast.makeText(context, resources.getString(R.string.terminal_open_failed, reason), Toast.LENGTH_LONG).show()
            return
        }
        SessionService.ensureRunning(context)
    }

    desktop.install = {
        newTab(INSTALL_DESKTOP)
        destination = Destination.TERMINAL
    }
    desktop.starting = { askForNotifications() }
    // The controller outlives this screen.
    DisposableEffect(desktop) {
        onDispose {
            desktop.install = {}
            desktop.starting = {}
        }
    }

    val chat = @Composable { modifier: Modifier -> AgentRoute(linux, agent, modifier) }
    val terminal = @Composable { modifier: Modifier -> TerminalPane(linux, settings, { newTab() }, modifier) }
    val desktopPane = @Composable { modifier: Modifier -> DesktopRoute(linux, desktop, modifier) }
    val settingsPane = @Composable { modifier: Modifier ->
        SettingsRoute(linux, agent, diagnostics, settings, BuildConfig.VERSION_NAME, NativeInfo.describe(), modifier)
    }

    Box(Modifier.fillMaxSize()) {
        Backdrop()
        if (wide) {
            Scaffold(containerColor = Color.Transparent, contentColor = MaterialTheme.colorScheme.onBackground) { padding ->
                // Consumed, so that the chat's imePadding adds only what the keyboard covers beyond the system bars.
                Row(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                    NavigationRail {
                        NavigationRailItem(
                            selected = destination == Destination.CHAT || destination == Destination.TERMINAL,
                            onClick = { destination = Destination.TERMINAL },
                            icon = { Icon(painterResource(TerminalR.drawable.ic_terminal), contentDescription = null) },
                            label = { Text(stringResource(R.string.nav_workspace)) },
                        )
                        if (DesktopEntry.available) {
                            NavigationRailItem(
                                selected = destination == Destination.DESKTOP,
                                onClick = { destination = Destination.DESKTOP },
                                icon = { Icon(painterResource(R.drawable.ic_desktop_windows), contentDescription = null) },
                                label = { Text(stringResource(R.string.nav_desktop)) },
                            )
                        }
                        NavigationRailItem(
                            selected = destination == Destination.SETTINGS,
                            onClick = { destination = Destination.SETTINGS },
                            icon = { Icon(painterResource(R.drawable.ic_settings), contentDescription = null) },
                            label = { Text(stringResource(R.string.nav_settings)) },
                        )
                    }
                    when (destination) {
                        Destination.SETTINGS -> settingsPane(Modifier.weight(1f))
                        Destination.DESKTOP -> desktopPane(Modifier.weight(1f))
                        else -> SplitPanes(start = chat, end = terminal, modifier = Modifier.weight(1f))
                    }
                }
            }
        } else {
            val pages = Destination.entries.filter { it != Destination.DESKTOP || DesktopEntry.available }
            val pager = rememberPagerState(pages.indexOf(destination).coerceAtLeast(0)) { pages.size }
            val scope = rememberCoroutineScope()
            LaunchedEffect(pager.settledPage) { destination = pages[pager.settledPage] }
            LaunchedEffect(destination) {
                val page = pages.indexOf(destination)
                if (page >= 0 && page != pager.settledPage) pager.animateScrollToPage(page)
            }
            ReleaseFocusOnPageChange(pager)
            Scaffold(
                containerColor = Color.Transparent,
                contentColor = MaterialTheme.colorScheme.onBackground,
                bottomBar = {
                    BottomBar(
                        pages.map {
                            when (it) {
                                Destination.CHAT -> Segment(stringResource(R.string.nav_chat), R.drawable.ic_smart_toy)
                                Destination.TERMINAL -> Segment(stringResource(R.string.nav_terminal), TerminalR.drawable.ic_terminal)
                                Destination.DESKTOP -> Segment(stringResource(R.string.nav_desktop), R.drawable.ic_desktop_windows)
                                Destination.SETTINGS -> Segment(stringResource(R.string.nav_settings), R.drawable.ic_settings)
                            }
                        },
                        selected = pager.targetPage,
                        onSelect = { scope.launch { pager.animateScrollToPage(it) } },
                    )
                },
            ) { padding ->
                // Consumed, so that the chat's imePadding adds only what the keyboard covers beyond the bottom bar.
                HorizontalPager(
                    pager,
                    Modifier.padding(padding).consumeWindowInsets(padding),
                    beyondViewportPageCount = pages.size - 1,
                ) { page ->
                    val offScreen = Modifier.pagerPageFocus(pager, page)
                    when (pages[page]) {
                        Destination.CHAT -> chat(offScreen)
                        Destination.TERMINAL -> terminal(offScreen)
                        Destination.DESKTOP -> desktopPane(offScreen)
                        Destination.SETTINGS -> settingsPane(offScreen)
                    }
                }
            }
        }
    }
}
