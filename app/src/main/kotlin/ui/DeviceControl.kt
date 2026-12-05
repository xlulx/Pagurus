package io.github.xlulx.pagurus.ui

import android.content.Context
import androidx.core.content.edit
import io.github.xlulx.pagurus.adb.AdbKey
import io.github.xlulx.pagurus.adb.Device
import io.github.xlulx.pagurus.adb.Endpoint
import io.github.xlulx.pagurus.adb.ShellResult
import io.github.xlulx.pagurus.adb.WirelessDebugging
import io.github.xlulx.pagurus.agent.AppToolResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What device control needs from the device, so tests can stand in for it. */
interface DeviceLink {
    /** null if wireless debugging is off or unreachable. */
    suspend fun findConnect(): Endpoint?

    suspend fun pair(endpoint: Endpoint, code: String)

    suspend fun run(endpoint: Endpoint, command: String): ShellResult

    fun forget()
}

sealed interface DeviceMessage {
    data object Pairing : DeviceMessage

    data object Paired : DeviceMessage

    data class PairFailed(val reason: String) : DeviceMessage

    data object Testing : DeviceMessage

    data class Connected(val packages: Int) : DeviceMessage

    data object WirelessDebuggingOff : DeviceMessage

    data class Failed(val reason: String) : DeviceMessage
}

/** [enabled] lives only in memory, so device control is off again after the app restarts. */
data class DeviceControlState(
    val enabled: Boolean = false,
    val paired: Boolean = false,
    val message: DeviceMessage? = null,
)

class DeviceControl(
    private val link: DeviceLink,
    private val scope: CoroutineScope,
    paired: Boolean,
    private val savePaired: (Boolean) -> Unit,
) {
    private val mutableState = MutableStateFlow(DeviceControlState(paired = paired))
    val state: StateFlow<DeviceControlState> = mutableState.asStateFlow()

    /** The caller makes sure notifications are allowed first: pairing needs them. */
    fun setEnabled(on: Boolean) {
        if (on == state.value.enabled) return
        mutableState.update { it.copy(enabled = on, message = null) }
        if (!on && state.value.paired) {
            // Best effort: wireless debugging may already be off, or the device on another network.
            scope.launch { runCatching { link.findConnect()?.let { link.run(it, Device.WIRELESS_DEBUGGING_OFF) } } }
        }
    }

    fun pairingStarted() = mutableState.update { it.copy(message = DeviceMessage.Pairing) }

    suspend fun pair(endpoint: Endpoint, code: String): Result<Unit> {
        val result = runCatching { link.pair(endpoint, code) }
        result.onSuccess {
            savePaired(true)
            mutableState.update { it.copy(paired = true, message = DeviceMessage.Paired) }
        }.onFailure { e ->
            mutableState.update { it.copy(message = DeviceMessage.PairFailed(reason(e))) }
        }
        return result
    }

    fun pairingCancelled() = mutableState.update {
        if (it.message == DeviceMessage.Pairing) it.copy(message = null) else it
    }

    fun test() {
        if (state.value.message == DeviceMessage.Testing) return
        mutableState.update { it.copy(message = DeviceMessage.Testing) }
        scope.launch {
            val message = try {
                val endpoint = link.findConnect()
                if (endpoint == null) {
                    DeviceMessage.WirelessDebuggingOff
                } else {
                    val result = link.run(endpoint, Device.LIST_PACKAGES)
                    if (result.exitCode == 0) {
                        DeviceMessage.Connected(Device.packageCount(result.output))
                    } else {
                        DeviceMessage.Failed(result.output.trim().ifEmpty { "exit ${result.exitCode}" })
                    }
                }
            } catch (e: Exception) {
                DeviceMessage.Failed(reason(e))
            }
            mutableState.update { it.copy(message = message) }
        }
    }

    /** The last port found, tried first: discovery takes seconds. */
    @Volatile private var endpoint: Endpoint? = null

    /** For the agent's [DeviceTool]: the output, or why the command could not run. */
    suspend fun runForAgent(command: String): AppToolResult {
        val current = state.value
        if (!current.enabled) return AppToolResult(OFF, isError = true)
        if (!current.paired) return AppToolResult(NOT_PAIRED, isError = true)
        return try {
            val result = try {
                link.run(endpoint ?: connect() ?: return AppToolResult(WIRELESS_OFF, isError = true), command)
            } catch (e: Exception) {
                // The port changes when wireless debugging restarts, e.g. after the Wi-Fi network changed.
                if (endpoint == null) throw e
                endpoint = null
                link.run(connect() ?: return AppToolResult(WIRELESS_OFF, isError = true), command)
            }
            AppToolResult(DeviceTool.output(result))
        } catch (e: Exception) {
            endpoint = null
            AppToolResult(reason(e), isError = true)
        }
    }

    private suspend fun connect(): Endpoint? = link.findConnect().also { endpoint = it }

    fun forget() {
        endpoint = null
        link.forget()
        savePaired(false)
        mutableState.update { it.copy(paired = false, message = null) }
    }

    private fun reason(e: Throwable) = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName

    companion object {
        private const val OFF = "Device control is off. The user can turn it on in Pagurus' Settings, Agent tab."
        private const val NOT_PAIRED = "This device is not paired yet. The user pairs it in Pagurus' Settings, Agent tab."
        private const val WIRELESS_OFF =
            "Wireless debugging is off, or the device is not on Wi-Fi. Ask the user to turn on Wireless debugging in Developer options."
        private const val PREFS = "device_control"
        private const val KEY_PAIRED = "paired"

        @Volatile private var instance: DeviceControl? = null

        fun get(context: Context): DeviceControl =
            instance ?: synchronized(this) { instance ?: create(context.applicationContext).also { instance = it } }

        private fun create(context: Context): DeviceControl {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val link = object : DeviceLink {
                // Loads Kadb only once device control is used.
                private val key by lazy { AdbKey.use(context.filesDir) }

                override suspend fun findConnect() = WirelessDebugging.find(context, WirelessDebugging.CONNECT)

                override suspend fun pair(endpoint: Endpoint, code: String) {
                    key
                    Device.pair(endpoint, code)
                }

                override suspend fun run(endpoint: Endpoint, command: String): ShellResult {
                    key
                    return Device.run(endpoint, command)
                }

                override fun forget() = AdbKey.forget(context.filesDir)
            }
            return DeviceControl(
                link,
                CoroutineScope(SupervisorJob() + Dispatchers.Default),
                paired = prefs.getBoolean(KEY_PAIRED, false) && AdbKey.exists(context.filesDir),
                savePaired = { paired -> prefs.edit { putBoolean(KEY_PAIRED, paired) } },
            )
        }
    }
}
