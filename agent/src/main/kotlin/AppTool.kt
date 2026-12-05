package io.github.xlulx.pagurus.agent

import org.json.JSONArray
import org.json.JSONObject

/** A tool the app serves to the agent. It runs in the app, outside the Linux environment. */
interface AppTool {
    val name: String
    val description: String
    val inputSchema: JSONObject

    /** Runs on a thread of its own and may block. */
    fun call(arguments: JSONObject): AppToolResult
}

data class AppToolResult(val text: String, val isError: Boolean = false)

object AppTools {
    /** The MCP server that serves them. */
    const val SERVER = "pagurus"

    /** As Claude Code names a tool, e.g. in permission requests. */
    fun qualifiedName(tool: String) = "mcp__${SERVER}__$tool"
}

/**
 * [AppTool]s as one MCP server that Claude Code reaches over its control channel: it names the server in
 * `initialize` and passes JSON-RPC messages to it in `mcp_message` requests (recorded in the app-tool fixture).
 */
internal class AppToolServer(private val tools: List<AppTool>) {
    /** The tool a `tools/call` message names; null for other messages. */
    fun toolCall(message: JSONObject): Pair<AppTool?, JSONObject>? {
        if (message.optString("method") != "tools/call") return null
        val params = message.optJSONObject("params") ?: JSONObject()
        return tools.firstOrNull { it.name == params.optString("name") } to (params.optJSONObject("arguments") ?: JSONObject())
    }

    /** The JSON-RPC answer to any message but `tools/call`. */
    fun answer(message: JSONObject): JSONObject {
        val method = message.optString("method")
        // Claude Code expects an answer to notifications too; the SDKs send an empty result.
        if (!message.has("id") || method.startsWith("notifications/")) return reply(0, JSONObject())
        val id = message.get("id")
        return when (method) {
            "initialize" -> reply(
                id,
                JSONObject()
                    .put("protocolVersion", message.optJSONObject("params")?.optString("protocolVersion")?.takeIf { it.isNotEmpty() } ?: PROTOCOL_VERSION)
                    .put("capabilities", JSONObject().put("tools", JSONObject()))
                    .put("serverInfo", JSONObject().put("name", AppTools.SERVER).put("version", "1")),
            )
            "tools/list" -> reply(
                id,
                JSONObject().put(
                    "tools",
                    JSONArray(
                        tools.map {
                            JSONObject().put("name", it.name).put("description", it.description).put("inputSchema", it.inputSchema)
                        },
                    ),
                ),
            )
            "ping" -> reply(id, JSONObject())
            else -> JSONObject().put("jsonrpc", "2.0").put("id", id)
                .put("error", JSONObject().put("code", METHOD_NOT_FOUND).put("message", "Method not found: $method"))
        }
    }

    fun result(message: JSONObject, result: AppToolResult): JSONObject = reply(
        message.opt("id") ?: 0,
        JSONObject()
            .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", result.text)))
            .put("isError", result.isError),
    )

    private fun reply(id: Any, result: JSONObject) = JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result)

    companion object {
        private const val PROTOCOL_VERSION = "2025-06-18"
        private const val METHOD_NOT_FOUND = -32601

        /** The id of the tool_use block behind a `tools/call` message. */
        fun toolUseId(message: JSONObject): String? =
            message.optJSONObject("params")?.optJSONObject("_meta")?.optStringOrNull("claudecode/toolUseId")
    }
}
