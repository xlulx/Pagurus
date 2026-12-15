package io.github.xlulx.pagurus.ui

import android.content.Context
import androidx.core.content.edit
import io.github.xlulx.pagurus.adb.AdbKey
import io.github.xlulx.pagurus.adb.Device
import io.github.xlulx.pagurus.adb.Endpoint
import io.github.xlulx.pagurus.adb.MaybeRanException
import io.github.xlulx.pagurus.adb.NotAllowedException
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

/** So tests can stand in for the device. */
interface DeviceLink {
    suspend fun findConnect(): Endpoint?

    suspend fun pair(endpoint: Endpoint, code: String)

    /** See [Device.run]. */
    suspend fun run(endpoint: Endpoint, command: String, allowed: () -> Boolean = { true }): ShellResult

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

    /** Ended by turning off or forgetting, so that no pairing outlives the decision it was started under. */
    private var attempt = 0

    /**
     * Ended by turning off or forgetting. A command keeps the grant it was admitted under, so turning on again does not
     * let through one that was waiting to connect.
     */
    private var grant = 0

    /** The caller makes sure notifications are allowed first: pairing needs them. */
    fun setEnabled(on: Boolean) {
        synchronized(this) {
            if (on == state.value.enabled) return
            if (!on) {
                attempt++
                grant++
            }
            mutableState.update { it.copy(enabled = on, message = null) }
        }
        if (!on && state.value.paired) {
            // Best effort: wireless debugging may already be off, or the device on another network. Held back while
            // device control is on again, but sent if it is turned off once more: that one may not reach the device.
            val stillOff = { !state.value.enabled }
            scope.launch { runCatching { link.findConnect()?.let { link.run(it, Device.WIRELESS_DEBUGGING_OFF, stillOff) } } }
        }
    }

    /** Returns the attempt, which a code must name. */
    fun pairingStarted(): Int = synchronized(this) {
        attempt++
        mutableState.update { it.copy(message = DeviceMessage.Pairing) }
        attempt
    }

    fun isCurrent(attempt: Int): Boolean = synchronized(this) { attempt == this.attempt && state.value.enabled }

    suspend fun pair(endpoint: Endpoint, code: String, attempt: Int): Result<Unit> {
        if (!isCurrent(attempt)) return Result.failure(PairingEndedException())
        val result = runCatching { link.pair(endpoint, code) }
        synchronized(this) {
            // Paired on the device all the same, but not here: the key is not trusted until paired again.
            if (!isCurrent(attempt)) return Result.failure(PairingEndedException())
            result.onSuccess {
                savePaired(true)
                mutableState.update { it.copy(paired = true, message = DeviceMessage.Paired) }
            }.onFailure { e ->
                mutableState.update { it.copy(message = DeviceMessage.PairFailed(reason(e))) }
            }
        }
        return result
    }

    fun pairingCancelled(attempt: Int) = synchronized(this) {
        if (attempt == this.attempt) {
            mutableState.update { if (it.message == DeviceMessage.Pairing) it.copy(message = null) else it }
        }
    }

    class PairingEndedException : IllegalStateException("device control was turned off or forgotten")

    /** The latest test: only it may replace its Testing message. */
    private var testing = 0

    fun test() {
        val (allowed, mine) = synchronized(this) {
            if (state.value.message == DeviceMessage.Testing) return
            mutableState.update { it.copy(message = DeviceMessage.Testing) }
            allowedUnder(grant) to ++testing
        }
        scope.launch {
            val message = try {
                val endpoint = link.findConnect()
                if (endpoint == null) {
                    DeviceMessage.WirelessDebuggingOff
                } else {
                    val result = link.run(endpoint, Device.LIST_PACKAGES, allowed)
                    if (result.exitCode == 0) {
                        DeviceMessage.Connected(Device.packageCount(result.output))
                    } else {
                        DeviceMessage.Failed(result.output.trim().ifEmpty { "exit ${result.exitCode}" })
                    }
                }
            } catch (e: NotAllowedException) {
                // Turned off or forgotten meanwhile, which cleared the message.
                null
            } catch (e: Exception) {
                DeviceMessage.Failed(reason(e))
            }
            synchronized(this@DeviceControl) {
                if (mine == testing) mutableState.update { if (it.message == DeviceMessage.Testing) it.copy(message = message) else it }
            }
        }
    }

    /** Tried first: discovery takes seconds. */
    @Volatile private var endpoint: Endpoint? = null

    private fun allowedUnder(admitted: Int): () -> Boolean =
        { synchronized(this) { grant == admitted && state.value.let { it.enabled && it.paired } } }

    /** Allowed is checked again right before the command is sent, after any discovery. */
    suspend fun runForAgent(command: String): AppToolResult {
        val allowed = synchronized(this) {
            refusal()?.let { return it }
            allowedUnder(grant)
        }
        return try {
            val result = try {
                link.run(endpoint ?: connect() ?: return AppToolResult(WIRELESS_OFF, isError = true), command, allowed)
            } catch (e: MaybeRanException) {
                throw e
            } catch (e: NotAllowedException) {
                throw e
            } catch (e: Exception) {
                // Nothing reached the device. The port changes when wireless debugging restarts, e.g. on another network.
                if (endpoint == null) throw e
                endpoint = null
                link.run(connect() ?: return AppToolResult(WIRELESS_OFF, isError = true), command, allowed)
            }
            AppToolResult(DeviceTool.output(result))
        } catch (e: NotAllowedException) {
            refusal() ?: AppToolResult(TURNED_OFF, isError = true)
        } catch (e: MaybeRanException) {
            endpoint = null
            AppToolResult(MAYBE_RAN.format(reason(e)), isError = true)
        } catch (e: Exception) {
            endpoint = null
            AppToolResult(reason(e), isError = true)
        }
    }

    private fun refusal(): AppToolResult? = state.value.let {
        when {
            !it.enabled -> AppToolResult(OFF, isError = true)
            !it.paired -> AppToolResult(NOT_PAIRED, isError = true)
            else -> null
        }
    }

    private suspend fun connect(): Endpoint? = link.findConnect().also { endpoint = it }

    fun forget() {
        synchronized(this) {
            attempt++
            grant++
            endpoint = null
            link.forget()
            savePaired(false)
            mutableState.update { it.copy(paired = false, message = null) }
        }
    }

    private fun reason(e: Throwable) = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName

    companion object {
        private const val OFF = "Device control is off. The user can turn it on in Pagurus' Settings, Agent tab."
        private const val TURNED_OFF = "Device control was turned off while this command waited, so it was not sent."
        private const val NOT_PAIRED = "This device is not paired yet. The user pairs it in Pagurus' Settings, Agent tab."
        private const val WIRELESS_OFF =
            "Wireless debugging is off, or the device is not on Wi-Fi. Ask the user to turn on Wireless debugging in Developer options."
        private const val MAYBE_RAN =
            "The connection broke after the command was sent (%s), so it may have run. Check before running it again."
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

                override suspend fun run(endpoint: Endpoint, command: String, allowed: () -> Boolean): ShellResult {
                    key
                    return Device.run(endpoint, command, allowed)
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
