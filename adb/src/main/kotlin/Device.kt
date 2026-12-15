package io.github.xlulx.pagurus.adb

import com.flyfishxu.kadb.Kadb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

data class Endpoint(val host: String, val port: Int)

data class ShellResult(val output: String, val exitCode: Int)

/** Nothing was sent: device control was turned off, or the pairing forgotten, while connecting. */
class NotAllowedException : IOException("device control is no longer allowed")

/** The command was on its way and may have run: running it again could do it twice. */
class MaybeRanException(cause: Throwable) : IOException(cause.message ?: cause.javaClass.simpleName, cause)

/** Runs as Android's shell user. Needs [AdbKey.use] first. */
object Device {
    const val NAME = "Pagurus"
    const val LIST_PACKAGES = "pm list packages"
    const val WIRELESS_DEBUGGING_OFF = "settings put global adb_wifi_enabled 0"

    suspend fun pair(endpoint: Endpoint, code: String) {
        Kadb.pair(endpoint.host, endpoint.port, code, NAME)
    }

    /** [allowed] is asked once connected, right before the command is sent: a refusal sends nothing. */
    suspend fun run(endpoint: Endpoint, command: String, allowed: () -> Boolean = { true }): ShellResult =
        withContext(Dispatchers.IO) {
            Kadb.create(endpoint.host, endpoint.port, CONNECT_TIMEOUT_MS, SOCKET_TIMEOUT_MS).use { adb ->
                // Connects, and sends nothing to the shell yet.
                adb.supportsFeature(SHELL_V2)
                if (!allowed()) throw NotAllowedException()
                val response = try {
                    adb.shell(command)
                } catch (e: Exception) {
                    throw MaybeRanException(e)
                }
                ShellResult(response.allOutput, response.exitCode)
            }
        }

    fun packageCount(output: String) = output.lineSequence().count { it.startsWith("package:") }

    private const val SHELL_V2 = "shell_v2"
    private const val CONNECT_TIMEOUT_MS = 5_000
    private const val SOCKET_TIMEOUT_MS = 60_000
}
