package io.github.xlulx.pagurus.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.xlulx.pagurus.R

data class DeviceControlUi(
    val state: DeviceControlState = DeviceControlState(),
    /** Wireless debugging needs Android 11. */
    val supported: Boolean = false,
    /** Set after the user turned the switch on while notifications were not allowed. */
    val notificationsBlocked: Boolean = false,
    val xiaomi: Boolean = false,
)

data class DeviceControlActions(
    val onEnabled: (Boolean) -> Unit = {},
    val onPair: () -> Unit = {},
    val onTest: () -> Unit = {},
    val onForget: () -> Unit = {},
    val onOpenDeveloperOptions: () -> Unit = {},
)

@Composable
fun DeviceControlSection(ui: DeviceControlUi, actions: DeviceControlActions) {
    if (!ui.supported) {
        Text(stringResource(R.string.device_needs_android_11), style = MaterialTheme.typography.bodyMedium)
        return
    }
    val state = ui.state
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.device_switch), style = MaterialTheme.typography.bodyLarge)
                Text(stringResource(R.string.device_hint), style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = state.enabled, onCheckedChange = actions.onEnabled)
        }
        if (ui.notificationsBlocked && !state.enabled) {
            Text(
                stringResource(R.string.device_needs_notifications),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (state.enabled) {
            val message = state.message
            Text(
                statusText(state),
                color = if (message is DeviceMessage.PairFailed || message is DeviceMessage.Failed) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!state.paired) {
                    Button(onClick = actions.onPair, enabled = message != DeviceMessage.Pairing) {
                        Text(stringResource(R.string.device_pair))
                    }
                } else {
                    Button(onClick = actions.onTest, enabled = message != DeviceMessage.Testing) {
                        Text(stringResource(R.string.device_test))
                    }
                    TextButton(onClick = actions.onForget) { Text(stringResource(R.string.device_forget)) }
                }
                if (message == DeviceMessage.WirelessDebuggingOff || message == DeviceMessage.Pairing) {
                    OutlinedButton(onClick = actions.onOpenDeveloperOptions) {
                        Text(stringResource(R.string.device_open_developer))
                    }
                }
            }
            if (ui.xiaomi) Text(stringResource(R.string.device_xiaomi), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun statusText(state: DeviceControlState): String = when (val message = state.message) {
    DeviceMessage.Pairing -> stringResource(R.string.device_pairing)
    DeviceMessage.Paired -> stringResource(R.string.device_paired)
    is DeviceMessage.PairFailed -> stringResource(R.string.device_pair_error, message.reason)
    DeviceMessage.Testing -> stringResource(R.string.device_testing)
    is DeviceMessage.Connected -> pluralStringResource(R.plurals.device_connected, message.packages, message.packages)
    DeviceMessage.WirelessDebuggingOff -> stringResource(R.string.device_wireless_off)
    is DeviceMessage.Failed -> stringResource(R.string.device_failed, message.reason)
    null -> stringResource(if (state.paired) R.string.device_paired else R.string.device_not_paired)
}
