package io.github.xlulx.pagurus.ui

import io.github.xlulx.pagurus.adb.ShellResult
import io.github.xlulx.pagurus.agent.AppTool
import io.github.xlulx.pagurus.agent.AppToolResult
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/** adb shell for the agent, through the app: the Linux environment never gets the key. */
class DeviceTool(private val control: DeviceControl) : AppTool {
    override val name = NAME

    override val description =
        "Runs a shell command on this Android device as Android's shell user (adb shell over wireless debugging), " +
            "outside the Linux environment. For Android itself: pm, am, cmd, settings, dumpsys, input, screencap, logcat -d. " +
            "Works only while the user has turned on device control in Pagurus' Settings. " +
            "Returns the output; a non-zero exit code is reported at the end."

    override val inputSchema: JSONObject = JSONObject(
        """{"type":"object","properties":{"command":{"type":"string","description":"The command, run by Android's sh"}},"required":["command"]}""",
    )

    override fun call(arguments: JSONObject): AppToolResult {
        val command = arguments.optString("command").trim()
        if (command.isEmpty()) return AppToolResult("No command given.", isError = true)
        return runBlocking { control.runForAgent(command) }
    }

    companion object {
        const val NAME = "adb_shell"
        private const val MAX_OUTPUT = 50_000

        fun output(result: ShellResult): String {
            val text = result.output.let {
                if (it.length > MAX_OUTPUT) it.take(MAX_OUTPUT) + "\n… ${it.length - MAX_OUTPUT} more characters" else it
            }
            return if (result.exitCode == 0) text.ifEmpty { "(no output)" } else "$text\n(exit code ${result.exitCode})".trimStart()
        }
    }
}
