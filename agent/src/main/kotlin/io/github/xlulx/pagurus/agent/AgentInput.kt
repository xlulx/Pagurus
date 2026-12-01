package io.github.xlulx.pagurus.agent

import org.json.JSONArray
import org.json.JSONObject

/**
 * The lines the app writes to Claude Code's stdin with
 * `--input-format stream-json`: user messages, answers to permission
 * requests and control requests such as an interrupt.
 */
object AgentInput {
    /** A message from the user. */
    fun userMessage(text: String): String = JSONObject()
        .put("type", "user")
        .put(
            "message",
            JSONObject()
                .put("role", "user")
                .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", text))),
        )
        .toString()

    /**
     * Lets the tool run with [input] (the request's input, or the user's edit
     * of it). [rules] are suggestions from [AgentEvent.PermissionRequest.suggestions]
     * to keep, so Claude Code stops asking for calls like this one.
     */
    fun allow(requestId: String, input: JSONObject, rules: JSONArray? = null): String {
        val answer = JSONObject().put("behavior", "allow").put("updatedInput", input)
        if (rules != null && rules.length() > 0) answer.put("updatedPermissions", rules)
        return controlResponse(requestId, answer)
    }

    /**
     * The rules among Claude Code's [suggestions] that allow calls like this
     * one, kept for this session only (Claude Code proposes saving them in
     * the project's settings). Other suggestions, such as switching the
     * permission mode, are left out.
     */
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

    /** Refuses the tool call; Claude Code passes [message] to the model. */
    fun deny(requestId: String, message: String = DENIED): String =
        controlResponse(requestId, JSONObject().put("behavior", "deny").put("message", message))

    /** Stops the current turn. Claude Code answers with a control response and ends the turn. */
    fun interrupt(requestId: String): String = controlRequest(requestId, JSONObject().put("subtype", "interrupt"))

    /** Changes the permission mode for the rest of the session. */
    fun setPermissionMode(requestId: String, mode: PermissionMode): String =
        controlRequest(requestId, JSONObject().put("subtype", "set_permission_mode").put("mode", mode.protocolName))

    /** Changes the model for the rest of the session; null goes back to Claude Code's default. */
    fun setModel(requestId: String, model: String?): String =
        controlRequest(requestId, JSONObject().put("subtype", "set_model").put("model", model ?: "default"))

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
