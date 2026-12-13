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
import io.github.xlulx.pagurus.ui.LinuxController
import io.github.xlulx.pagurus.ui.ReleaseFocusOnPageChange
import io.github.xlulx.pagurus.ui.Segment
import io.github.xlulx.pagurus.ui.SettingsRoute
import io.github.xlulx.pagurus.ui.SplitPanes
import io.github.xlulx.pagurus.ui.TerminalPane
import io.github.xlulx.pagurus.ui.pagerPageFocus
import io.github.xlulx.pagurus.ui.rememberAgentController
import io.github.xlulx.pagurus.ui.rememberDiagnostics
import io.github.xlulx.pagurus.ui.rememberLinuxController
import io.github.xlulx.pagurus.ui.theme.Backdrop
import io.github.xlulx.pagurus.ui.theme.PagurusTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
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
private enum class Destination { CHAT, TERMINAL, SETTINGS }

/** Material's "expanded" width class. */
private val SIDE_BY_SIDE_MIN_WIDTH = 840.dp

@Composable
private fun PagurusApp(settings: AppSettings) {
    val context = LocalContext.current
    val linux = rememberLinuxController()
    val agent = rememberAgentController(linux)
    val diagnostics = rememberDiagnostics(linux.environment) { agent.state.status }
    LaunchedEffect(linux.state.installedVersion) { agent.refresh() }
    var destination by rememberSaveable { mutableStateOf(Destination.TERMINAL) }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        SessionService.refresh(context)
    }
    val windowWidth = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
    val wide = windowWidth >= SIDE_BY_SIDE_MIN_WIDTH

    val resources = LocalResources.current

    fun newTab() {
        if (linux.state.installedVersion == null) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            // The session notification is how Android lets the app keep shells running.
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val launch = try {
            linux.environment.terminalLaunch()
        } catch (e: Exception) {
            // For example while Linux is busy with an update.
            val reason = e.message ?: e.javaClass.simpleName
            Toast.makeText(context, resources.getString(R.string.terminal_open_failed, reason), Toast.LENGTH_LONG).show()
            return
        }
        TerminalTabs.open(context, launch)
        SessionService.ensureRunning(context)
    }

    val chat = @Composable { modifier: Modifier -> AgentRoute(linux, agent, modifier) }
    val terminal = @Composable { modifier: Modifier -> TerminalPane(linux, settings, ::newTab, modifier) }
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
                            selected = destination != Destination.SETTINGS,
                            onClick = { destination = Destination.TERMINAL },
                            icon = { Icon(painterResource(TerminalR.drawable.ic_terminal), contentDescription = null) },
                            label = { Text(stringResource(R.string.nav_workspace)) },
                        )
                        NavigationRailItem(
                            selected = destination == Destination.SETTINGS,
                            onClick = { destination = Destination.SETTINGS },
                            icon = { Icon(painterResource(R.drawable.ic_settings), contentDescription = null) },
                            label = { Text(stringResource(R.string.nav_settings)) },
                        )
                    }
                    if (destination == Destination.SETTINGS) {
                        settingsPane(Modifier.weight(1f))
                    } else {
                        SplitPanes(start = chat, end = terminal, modifier = Modifier.weight(1f))
                    }
                }
            }
        } else {
            val pages = Destination.entries
            val pager = rememberPagerState(destination.ordinal) { pages.size }
            val scope = rememberCoroutineScope()
            LaunchedEffect(pager.settledPage) { destination = pages[pager.settledPage] }
            ReleaseFocusOnPageChange(pager)
            Scaffold(
                containerColor = Color.Transparent,
                contentColor = MaterialTheme.colorScheme.onBackground,
                bottomBar = {
                    BottomBar(
                        listOf(
                            Segment(stringResource(R.string.nav_chat), R.drawable.ic_smart_toy),
                            Segment(stringResource(R.string.nav_terminal), TerminalR.drawable.ic_terminal),
                            Segment(stringResource(R.string.nav_settings), R.drawable.ic_settings),
                        ),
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
                        Destination.SETTINGS -> settingsPane(offScreen)
                    }
                }
            }
        }
    }
}
