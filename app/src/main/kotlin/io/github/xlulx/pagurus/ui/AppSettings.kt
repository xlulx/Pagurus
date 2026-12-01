package io.github.xlulx.pagurus.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import io.github.xlulx.pagurus.agent.ChatOptions
import io.github.xlulx.pagurus.agent.PermissionMode
import io.github.xlulx.pagurus.terminal.FontSize

/** User preferences, saved in SharedPreferences and observable from Compose. */
class AppSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var materialYou by mutableStateOf(prefs.getBoolean(KEY_MATERIAL_YOU, false))
        private set

    var terminalFontSize by mutableIntStateOf(prefs.getInt(KEY_FONT_SIZE, FontSize.DEFAULT))
        private set

    /** The agent's model and permission mode; see [AGENT_MODELS] and [AGENT_MODES]. */
    var chatOptions by mutableStateOf(readChatOptions(prefs))
        private set

    fun updateChatOptions(options: ChatOptions) {
        chatOptions = options.copy(resume = null)
        prefs.edit {
            if (options.model == null) remove(KEY_AGENT_MODEL) else putString(KEY_AGENT_MODEL, options.model)
            putString(KEY_AGENT_MODE, options.permissionMode.cliName)
        }
    }

    fun updateMaterialYou(enabled: Boolean) {
        materialYou = enabled
        prefs.edit { putBoolean(KEY_MATERIAL_YOU, enabled) }
    }

    fun updateTerminalFontSize(size: Int) {
        terminalFontSize = FontSize.clamp(size)
        prefs.edit { putInt(KEY_FONT_SIZE, terminalFontSize) }
    }

    companion object {
        private const val KEY_MATERIAL_YOU = "material_you"
        private const val KEY_FONT_SIZE = "terminal_font_size"
        private const val KEY_AGENT_MODEL = "agent_model"
        private const val KEY_AGENT_MODE = "agent_permission_mode"

        /** Model aliases Claude Code takes; null is its default for the account. */
        val AGENT_MODELS: List<String?> = listOf(null, "fable", "opus", "sonnet", "haiku")

        /** The permission modes offered. Bypass mode is left out: Claude Code refuses it as root. */
        val AGENT_MODES = listOf(PermissionMode.MANUAL, PermissionMode.ACCEPT_EDITS, PermissionMode.PLAN, PermissionMode.AUTO)

        /** The saved chat options, for code without an [AppSettings] (the chat outlives activities). */
        fun chatOptions(context: Context): ChatOptions =
            readChatOptions(context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE))

        private fun readChatOptions(prefs: android.content.SharedPreferences) = ChatOptions(
            model = prefs.getString(KEY_AGENT_MODEL, null)?.takeIf { it in AGENT_MODELS },
            permissionMode = prefs.getString(KEY_AGENT_MODE, null)?.let(PermissionMode::fromName)?.takeIf { it in AGENT_MODES }
                ?: PermissionMode.MANUAL,
        )
    }
}
