package io.github.xlulx.pagurus.adb

import com.flyfishxu.kadb.Kadb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class Endpoint(val host: String, val port: Int)

data class ShellResult(val output: String, val exitCode: Int)

/** Commands over wireless debugging, as Android's shell user. Needs [AdbKey.use] first. */
object Device {
    const val NAME = "Pagurus"
    const val LIST_PACKAGES = "pm list packages"
    const val WIRELESS_DEBUGGING_OFF = "settings put global adb_wifi_enabled 0"

    suspend fun pair(endpoint: Endpoint, code: String) {
        Kadb.pair(endpoint.host, endpoint.port, code, NAME)
    }

    suspend fun run(endpoint: Endpoint, command: String): ShellResult = withContext(Dispatchers.IO) {
        Kadb.create(endpoint.host, endpoint.port, CONNECT_TIMEOUT_MS, SOCKET_TIMEOUT_MS).use { adb ->
            val response = adb.shell(command)
            ShellResult(response.allOutput, response.exitCode)
        }
    }

    fun packageCount(output: String) = output.lineSequence().count { it.startsWith("package:") }

    private const val CONNECT_TIMEOUT_MS = 5_000
    private const val SOCKET_TIMEOUT_MS = 60_000
}
