package io.github.xlulx.pagurus.ui

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.NotificationManagerCompat
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import io.github.xlulx.pagurus.DesktopEntry
import io.github.xlulx.pagurus.PairingService
import io.github.xlulx.pagurus.R
import io.github.xlulx.pagurus.SessionService
import io.github.xlulx.pagurus.adb.PhantomProcesses
import io.github.xlulx.pagurus.agent.AgentStatus
import io.github.xlulx.pagurus.agent.ChatOptions
import io.github.xlulx.pagurus.agent.PermissionMode
import io.github.xlulx.pagurus.runtime.FastPathStatus
import io.github.xlulx.pagurus.runtime.SharedStorage
import io.github.xlulx.pagurus.ui.theme.PagurusTheme
import io.github.xlulx.pagurus.ui.theme.materialYouAvailable

@Composable
fun SettingsRoute(
    linux: LinuxController,
    agent: AgentController,
    diagnostics: DiagnosticsController,
    settings: AppSettings,
    version: String,
    nativeInfo: String,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var storageGranted by remember { mutableStateOf(SharedStorage.granted(context)) }
    val storagePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        storageGranted = SharedStorage.granted(context)
    }
    val allFilesAccess = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        storageGranted = SharedStorage.granted(context)
    }
    val power = remember { context.getSystemService(PowerManager::class.java) }
    val unrestricted = { power?.isIgnoringBatteryOptimizations(context.packageName) != false }
    var batteryUnrestricted by remember { mutableStateOf(unrestricted()) }
    val batterySettings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        batteryUnrestricted = unrestricted()
    }
    var backgroundNotifications by remember { mutableStateOf(SessionService.notificationsShown(context)) }
    val recheckNotifications = {
        backgroundNotifications = SessionService.notificationsShown(context)
        SessionService.refresh(context)
    }
    val notificationSettings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        recheckNotifications()
    }
    val openNotificationSettings = {
        notificationSettings.launch(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
        )
    }
    val backgroundPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        recheckNotifications()
        // Android shows its dialog no more once it was declined twice: then only the app's settings can allow it.
        val activity = context as? Activity
        if (!granted && activity?.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) == false) {
            openNotificationSettings()
        }
    }
    val allowNotifications = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            backgroundPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            openNotificationSettings()
        }
    }
    val allowStorage = {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                allFilesAccess.launch(
                    Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}")),
                )
            } catch (e: ActivityNotFoundException) {
                allFilesAccess.launch(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }
    LaunchedEffect(linux.state.installedVersion) {
        linux.checkForUpdate()
        linux.refreshFastPath()
        linux.refreshDiskUsage()
    }
    val device = remember { DeviceControl.get(context) }
    val deviceState by device.state.collectAsState()
    var notificationsBlocked by remember { mutableStateOf(false) }
    val notificationsAllowed = { NotificationManagerCompat.from(context).areNotificationsEnabled() }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notificationsBlocked = !notificationsAllowed()
        if (!notificationsBlocked) device.setEnabled(true)
    }
    val openDeveloperOptions = {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
    val deviceActions = DeviceControlActions(
        onEnabled = { on ->
            when {
                !on -> device.setEnabled(false)
                notificationsAllowed() -> {
                    notificationsBlocked = false
                    device.setEnabled(true)
                }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
                    notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                else -> notificationsBlocked = true
            }
        },
        onPair = {
            if (notificationsAllowed()) {
                PairingService.start(context)
                openWirelessDebugging(context)
            } else {
                device.setEnabled(false)
                notificationsBlocked = true
            }
        },
        onTest = device::test,
        onForget = device::forget,
        onOpenDeveloperOptions = { openWirelessDebugging(context) },
    )
    SettingsScreen(
        linux = linux.state,
        agent = agent.state,
        onSignOut = agent::signOut,
        onCheckAgent = agent::refresh,
        materialYou = settings.materialYou,
        phantom = remember { PhantomProcesses.status(context) },
        version = version,
        nativeInfo = nativeInfo,
        linuxActions = linux.actions,
        diagnostics = diagnostics.state,
        batteryUnrestricted = batteryUnrestricted,
        backgroundNotifications = backgroundNotifications,
        onNotifications = { on -> if (on) allowNotifications() else openNotificationSettings() },
        onBatterySettings = {
            batterySettings.launch(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()),
            )
        },
        onSaveDiagnostics = diagnostics::save,
        onShowCpu = diagnostics::showCpu,
        onMaterialYou = settings::updateMaterialYou,
        sharedStorage = settings.sharedStorage,
        sharedStorageGranted = storageGranted,
        onSharedStorage = { on ->
            settings.updateSharedStorage(on)
            if (on && !storageGranted) allowStorage()
        },
        onAllowSharedStorage = allowStorage,
        fastPath = settings.fastPath,
        onFastPath = { on ->
            settings.updateFastPath(on)
            linux.fastPathChanged(on)
        },
        onOpenDeveloperOptions = openDeveloperOptions,
        device = DeviceControlUi(
            state = deviceState,
            supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R,
            notificationsBlocked = notificationsBlocked,
            xiaomi = Build.MANUFACTURER.equals("Xiaomi", ignoreCase = true),
        ),
        deviceActions = deviceActions,
        onOpenDesktop = remember { DesktopEntry.opener(context) },
        modifier = modifier,
    )
}

private fun openWirelessDebugging(context: Context) {
    context.startActivity(
        Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            .putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
}

@Composable
fun SettingsScreen(
    linux: LinuxUiState,
    agent: AgentUiState,
    onSignOut: () -> Unit,
    onCheckAgent: () -> Unit,
    materialYou: Boolean,
    phantom: PhantomProcesses.Status,
    version: String,
    nativeInfo: String,
    linuxActions: LinuxActions,
    onMaterialYou: (Boolean) -> Unit,
    sharedStorage: Boolean,
    sharedStorageGranted: Boolean,
    onSharedStorage: (Boolean) -> Unit,
    onAllowSharedStorage: () -> Unit,
    fastPath: Boolean,
    onFastPath: (Boolean) -> Unit,
    onOpenDeveloperOptions: () -> Unit,
    modifier: Modifier = Modifier,
    device: DeviceControlUi = DeviceControlUi(),
    deviceActions: DeviceControlActions = DeviceControlActions(),
    diagnostics: DiagnosticsUiState = DiagnosticsUiState(),
    onSaveDiagnostics: () -> Unit = {},
    onShowCpu: () -> Unit = {},
    batteryUnrestricted: Boolean = true,
    onBatterySettings: () -> Unit = {},
    backgroundNotifications: Boolean = true,
    /** Apps cannot turn their own notifications off: off opens the system's notification settings. */
    onNotifications: (Boolean) -> Unit = {},
    /** Null where the build has no desktop. */
    onOpenDesktop: (() -> Unit)? = null,
) {
    var tab by rememberSaveable { mutableStateOf(SettingsTab.GENERAL) }
    // fillMaxWidth after widthIn, so that wide screens get at most 720 dp, centred.
    val width = Modifier.widthIn(max = 720.dp).fillMaxWidth()
    Column(modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(width.padding(start = 16.dp, top = 16.dp, end = 16.dp)) {
            Text(stringResource(R.string.nav_settings), style = MaterialTheme.typography.headlineMedium)
            SegmentedTabs(
                SettingsTab.entries.map { Segment(stringResource(it.title)) },
                tab.ordinal,
                { tab = SettingsTab.entries[it] },
                Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()),
            )
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            when (tab) {
                SettingsTab.GENERAL -> {
                    Section(stringResource(R.string.settings_appearance), width) {
                        MaterialYouRow(materialYou, onMaterialYou)
                    }
                    Section(stringResource(R.string.settings_background), width) {
                        NotificationsRow(backgroundNotifications, onNotifications)
                        if (phantom == PhantomProcesses.Status.ACTIVE) PhantomSection(onOpenDeveloperOptions)
                        if (!batteryUnrestricted) BatteryRow(onBatterySettings)
                    }
                    if (onOpenDesktop != null) {
                        Section(stringResource(R.string.settings_desktop), width) { DesktopRow(onOpenDesktop) }
                    }
                    Section(stringResource(R.string.settings_about), width) {
                        Text("${stringResource(R.string.app_name)} $version", style = MaterialTheme.typography.bodyMedium)
                        Text(nativeInfo, style = MaterialTheme.typography.bodySmall)
                        DiagnosticsRow(diagnostics, onSaveDiagnostics, onShowCpu)
                    }
                }
                SettingsTab.LINUX -> {
                    Section(stringResource(R.string.settings_linux), width) {
                        LinuxSection(linux, linuxActions)
                        linux.update?.let {
                            RootfsUpdateRow(it, linux.home.orEmpty(), enabled = linux.busy == null, onUpdate = linuxActions.update)
                        }
                    }
                    if (linux.installedVersion != null) {
                        Section(stringResource(R.string.settings_options), width) {
                            SharedStorageRow(sharedStorage, sharedStorageGranted, onSharedStorage, onAllowSharedStorage)
                            FastPathRow(fastPath, linux.fastPath, onFastPath)
                        }
                        Section(stringResource(R.string.settings_backup), width) { BackupSection(linux, linuxActions) }
                    }
                }
                SettingsTab.AGENT -> {
                    Section(stringResource(R.string.settings_agent), width) {
                        if (linux.installedVersion != null) {
                            AgentSection(agent, onSignOut, onCheckAgent)
                        } else {
                            Text(stringResource(R.string.settings_agent_needs_linux), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    if (linux.installedVersion != null) {
                        Section(stringResource(R.string.device_title), width) { DeviceControlSection(device, deviceActions) }
                    }
                }
            }
        }
    }
}

enum class SettingsTab(val title: Int) {
    GENERAL(R.string.settings_general),
    LINUX(R.string.settings_linux),
    AGENT(R.string.settings_agent),
}

@Composable
private fun DesktopRow(onOpen: () -> Unit) {
    Text(stringResource(R.string.settings_desktop_hint), style = MaterialTheme.typography.bodySmall)
    OutlinedButton(onClick = onOpen) { Text(stringResource(R.string.settings_desktop_open)) }
}

@Composable
private fun MaterialYouRow(materialYou: Boolean, onMaterialYou: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.settings_material_you), style = MaterialTheme.typography.bodyLarge)
            Text(
                stringResource(
                    if (materialYouAvailable) R.string.settings_material_you_hint else R.string.settings_material_you_unavailable,
                ),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Switch(checked = materialYou, onCheckedChange = onMaterialYou, enabled = materialYouAvailable)
    }
}

@Composable
private fun PhantomSection(onOpenDeveloperOptions: () -> Unit) {
    Text(stringResource(R.string.phantom_title), style = MaterialTheme.typography.bodyLarge)
    if (PhantomProcesses.hasDeveloperOption()) {
        Text(
            stringResource(R.string.phantom_body) + " " + stringResource(R.string.phantom_steps_14),
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedButton(onClick = onOpenDeveloperOptions) { Text(stringResource(R.string.phantom_open_developer)) }
    } else {
        Text(stringResource(R.string.phantom_body), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.phantom_steps_12), style = MaterialTheme.typography.bodySmall)
        SelectionContainer {
            Text(
                PhantomProcesses.ADB_COMMANDS.joinToString("\n"),
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.horizontalScroll(rememberScrollState()),
            )
        }
    }
}

@Composable
fun LinuxSection(
    linux: LinuxUiState,
    actions: LinuxActions,
) {
    var confirming by rememberSaveable { mutableStateOf<LinuxAction?>(null) }
    val home = linux.home.orEmpty()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            linux.installedVersion?.let { stringResource(R.string.env_installed, it) }
                ?: stringResource(R.string.env_not_installed),
            style = MaterialTheme.typography.titleMedium,
        )
        if (linux.installedVersion == null) {
            Text(stringResource(R.string.env_install_hint), style = MaterialTheme.typography.bodyMedium)
        }
        val idle = linux.busy == null
        if (linux.installedVersion != null) StorageUsage(linux.diskUsage, enabled = idle, onCleanUp = actions.cleanUp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (linux.installedVersion == null) {
                Button(onClick = actions.install, enabled = idle) { Text(stringResource(R.string.env_install)) }
                TextButton(onClick = actions.installFromFile, enabled = idle) { Text(stringResource(R.string.env_install_file)) }
            } else {
                Button(onClick = actions.runTest, enabled = idle) { Text(stringResource(R.string.env_run_test)) }
                OutlinedButton(onClick = { confirming = LinuxAction.RESET }, enabled = idle) {
                    Text(stringResource(R.string.env_reset))
                }
                OutlinedButton(onClick = { confirming = LinuxAction.REMOVE }, enabled = idle) {
                    Text(stringResource(R.string.env_remove))
                }
            }
        }
        linux.busy?.takeUnless { it.isBackup }?.let { Text(busyText(it), style = MaterialTheme.typography.bodyMedium) }
        if (linux.output.isNotEmpty()) {
            Text(
                linux.output,
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
    when (confirming) {
        LinuxAction.RESET -> ConfirmDialog(
            title = stringResource(R.string.env_reset_title),
            body = stringResource(R.string.env_reset_body, home),
            confirm = stringResource(R.string.env_reset),
            onConfirm = actions.reset,
            onDismiss = { confirming = null },
        )
        LinuxAction.REMOVE -> ConfirmDialog(
            title = stringResource(R.string.env_remove_title),
            body = stringResource(R.string.env_remove_body, home),
            confirm = stringResource(R.string.env_remove),
            onConfirm = actions.remove,
            onDismiss = { confirming = null },
        )
        null -> Unit
    }
}

/** Without the session notification, nothing keeps running with the screen off: it is how users see what runs. */
@Composable
fun NotificationsRow(enabled: Boolean, onEnabled: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(stringResource(R.string.settings_notifications), style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(R.string.settings_notifications_hint), style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = enabled, onCheckedChange = onEnabled)
    }
}

/** Android can still hold the app back in the background, wake lock or not, unless its battery use is unrestricted. */
@Composable
fun BatteryRow(onOpen: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.settings_battery), style = MaterialTheme.typography.bodyLarge)
        Text(stringResource(R.string.settings_battery_hint), style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = onOpen) { Text(stringResource(R.string.settings_battery_open)) }
    }
}

@Composable
private fun DiagnosticsRow(state: DiagnosticsUiState, onSave: () -> Unit, onShowCpu: () -> Unit) {
    Text(stringResource(R.string.diagnostics_hint), style = MaterialTheme.typography.bodySmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = onSave, enabled = !state.busy) { Text(stringResource(R.string.diagnostics_save)) }
        TextButton(onClick = onShowCpu, enabled = !state.cpuBusy) { Text(stringResource(R.string.diagnostics_cpu)) }
    }
    if (state.busy) Text(stringResource(R.string.diagnostics_collecting), style = MaterialTheme.typography.bodyMedium)
    if (state.output.isNotEmpty()) {
        Text(state.output, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
    }
    if (state.cpuBusy) Text(stringResource(R.string.diagnostics_cpu_measuring), style = MaterialTheme.typography.bodyMedium)
    if (state.cpu.isNotEmpty()) {
        Text(state.cpu, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
    }
}

private enum class LinuxAction { RESET, REMOVE }

private val Busy.isBackup get() = this is Busy.BackingUp || this is Busy.Restoring

@Composable
fun BackupSection(linux: LinuxUiState, actions: LinuxActions) {
    var confirming by rememberSaveable { mutableStateOf(false) }
    val idle = linux.busy == null
    Text(stringResource(R.string.env_backup_hint), style = MaterialTheme.typography.bodyMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = actions.backUp, enabled = idle) { Text(stringResource(R.string.env_back_up)) }
        TextButton(onClick = { confirming = true }, enabled = idle) { Text(stringResource(R.string.env_restore)) }
    }
    linux.busy?.takeIf { it.isBackup }?.let { Text(busyText(it), style = MaterialTheme.typography.bodyMedium) }
    if (linux.backupOutput.isNotEmpty()) {
        Text(linux.backupOutput, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
    }
    if (confirming) {
        ConfirmDialog(
            title = stringResource(R.string.env_restore_title),
            body = stringResource(R.string.env_restore_body, linux.home.orEmpty()),
            confirm = stringResource(R.string.env_restore_confirm),
            onConfirm = actions.restore,
            onDismiss = { confirming = false },
        )
    }
}

@Composable
private fun ConfirmDialog(title: String, body: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                onConfirm()
            }) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
fun RootfsUpdateRow(version: String, home: String, enabled: Boolean, onUpdate: () -> Unit) {
    var confirming by rememberSaveable { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.env_update_available, version),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        Button(onClick = { confirming = true }, enabled = enabled) { Text(stringResource(R.string.env_update)) }
    }
    if (confirming) {
        ConfirmDialog(
            title = stringResource(R.string.env_update_title),
            body = stringResource(R.string.env_update_body, version, home),
            confirm = stringResource(R.string.env_update),
            onConfirm = onUpdate,
            onDismiss = { confirming = false },
        )
    }
}

@Composable
fun SharedStorageRow(enabled: Boolean, granted: Boolean, onEnabled: (Boolean) -> Unit, onAllow: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.settings_shared_storage), style = MaterialTheme.typography.bodyLarge)
                Text(stringResource(R.string.settings_shared_storage_hint), style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = enabled, onCheckedChange = onEnabled)
        }
        if (enabled && !granted) {
            Text(
                stringResource(R.string.settings_shared_storage_needs_access),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedButton(onClick = onAllow) { Text(stringResource(R.string.settings_shared_storage_allow)) }
        }
    }
}

@Composable
fun FastPathRow(enabled: Boolean, status: FastPathStatus?, onEnabled: (Boolean) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.settings_fast_path), style = MaterialTheme.typography.bodyLarge)
                Text(stringResource(R.string.settings_fast_path_hint), style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = enabled, onCheckedChange = onEnabled)
        }
        if (enabled) {
            when (status) {
                null, FastPathStatus.Off -> Unit
                FastPathStatus.Checking -> Text(stringResource(R.string.settings_fast_path_checking), style = MaterialTheme.typography.bodySmall)
                FastPathStatus.On -> Text(stringResource(R.string.settings_fast_path_on), style = MaterialTheme.typography.bodySmall)
                is FastPathStatus.Failed -> Text(
                    stringResource(R.string.settings_fast_path_failed),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun AgentSection(agent: AgentUiState, onSignOut: () -> Unit, onCheckAgent: () -> Unit) {
    val status = agent.status
    Text(
        when {
            status == null -> stringResource(R.string.agent_checking)
            !status.installed -> stringResource(R.string.agent_not_installed)
            status.signedIn -> stringResource(R.string.agent_signed_in, status.version ?: "Claude Code")
            else -> stringResource(R.string.agent_signed_out, status.version ?: "Claude Code")
        },
        style = MaterialTheme.typography.bodyMedium,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (status?.signedIn == true) {
            OutlinedButton(onClick = onSignOut, enabled = agent.busy == null) { Text(stringResource(R.string.agent_sign_out)) }
        }
        TextButton(onClick = onCheckAgent, enabled = agent.busy == null) { Text(stringResource(R.string.agent_check)) }
    }
    agent.busy?.let { Text(busyText(it), style = MaterialTheme.typography.bodySmall) }
    agent.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
}

@Composable
private fun Section(title: String, modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(modifier) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

private const val MB = 1024L * 1024L

@Composable
private fun busyText(busy: Busy): String = when (busy) {
    Busy.Checking -> stringResource(R.string.env_checking)
    is Busy.Downloading -> stringResource(R.string.env_downloading, busy.done / MB, busy.total / MB)
    Busy.Copying -> stringResource(R.string.env_installing)
    is Busy.Unpacking -> pluralStringResource(R.plurals.env_unpacking, busy.files, busy.files)
    Busy.Running -> stringResource(R.string.env_running)
    Busy.Removing -> stringResource(R.string.env_removing)
    Busy.Cleaning -> stringResource(R.string.env_cleaning)
    is Busy.BackingUp -> stringResource(R.string.env_backing_up, busy.bytes / MB)
    is Busy.Restoring -> stringResource(R.string.env_restoring, busy.bytes / MB)
}

@Preview(widthDp = 400, heightDp = 900)
@Composable
private fun SettingsScreenPreview() {
    PagurusTheme {
        SettingsScreen(
            linux = LinuxUiState(installedVersion = "3", update = "4"),
            agent = AgentUiState(AgentStatus(true, "2.1.333 (Claude Code)", true, "claude.ai")),
            onSignOut = {}, onCheckAgent = {},
            materialYou = false,
            phantom = PhantomProcesses.Status.ACTIVE,
            version = "0.0.0-dev",
            nativeInfo = "native: ok",
            linuxActions = LinuxActions(), onMaterialYou = {},
            sharedStorage = true, sharedStorageGranted = false, onSharedStorage = {}, onAllowSharedStorage = {},
            fastPath = true, onFastPath = {},
            onOpenDeveloperOptions = {},
        )
    }
}
