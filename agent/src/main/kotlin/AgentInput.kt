package io.github.xlulx.pagurus.agent

import org.json.JSONArray
import org.json.JSONObject

object AgentInput {
    fun userMessage(text: String): String = JSONObject()
        .put("type", "user")
        .put(
            "message",
            JSONObject()
                .put("role", "user")
                .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", text))),
        )
        .toString()

    fun allow(requestId: String, input: JSONObject, rules: JSONArray? = null): String {
        val answer = JSONObject().put("behavior", "allow").put("updatedInput", input)
        if (rules != null && rules.length() > 0) answer.put("updatedPermissions", rules)
        return controlResponse(requestId, answer)
    }

    fun sessionRules(suggestions: JSONArray?): JSONArray {
        val rules = JSONArray()
        if (suggestions == null) return rules
        for (i in 0 until suggestions.length()) {
            val suggestion = suggestions.optJSONObject(i) ?: continue
            if (suggestion.optString("type") != "addRules" || suggestion.optString("behavior") != "allow") continue
            rules.put(JSONObject(suggestion.toString()).put("destination", "session"))
        }
        return rules
    }

    fun deny(requestId: String, message: String = DENIED): String =
        controlResponse(requestId, JSONObject().put("behavior", "deny").put("message", message))

    /** Claude Code answers with a control response and ends the turn. */
    fun interrupt(requestId: String): String = controlRequest(requestId, JSONObject().put("subtype", "interrupt"))

    fun setPermissionMode(requestId: String, mode: PermissionMode): String =
        controlRequest(requestId, JSONObject().put("subtype", "set_permission_mode").put("mode", mode.protocolName))

    fun setModel(requestId: String, model: String?): String =
        controlRequest(requestId, JSONObject().put("subtype", "set_model").put("model", model ?: "default"))

    fun initialize(requestId: String, mcpServers: List<String>): String = controlRequest(
        requestId,
        JSONObject().put("subtype", "initialize").put("sdkMcpServers", JSONArray(mcpServers)),
    )

    fun mcpResponse(requestId: String, reply: JSONObject): String =
        controlResponse(requestId, JSONObject().put("mcp_response", reply))

    const val DENIED = "The user denied this tool call."

    private fun controlResponse(requestId: String, answer: JSONObject): String = JSONObject()
        .put("type", "control_response")
        .put("response", JSONObject().put("subtype", "success").put("request_id", requestId).put("response", answer))
        .toString()

    private fun controlRequest(requestId: String, request: JSONObject): String = JSONObject()
        .put("type", "control_request")
        .put("request_id", requestId)
        .put("request", request)
        .toString()
}
