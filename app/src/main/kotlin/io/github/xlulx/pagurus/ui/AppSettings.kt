package io.github.xlulx.pagurus.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import io.github.xlulx.pagurus.agent.ChatOptions
import io.github.xlulx.pagurus.agent.ClaudeCode
import io.github.xlulx.pagurus.agent.PermissionMode
import io.github.xlulx.pagurus.terminal.FontSize

/** User preferences, saved in SharedPreferences and observable from Compose. */
class AppSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var materialYou by mutableStateOf(prefs.getBoolean(KEY_MATERIAL_YOU, false))
        private set

    var terminalFontSize by mutableIntStateOf(prefs.getInt(KEY_FONT_SIZE, FontSize.DEFAULT))
        private set

    /** Shared storage at /sdcard in Linux; it also needs the permission. */
    var sharedStorage by mutableStateOf(prefs.getBoolean(KEY_SHARED_STORAGE, false))
        private set

    /** The fast path in Linux, where its check passes. */
    var fastPath by mutableStateOf(prefs.getBoolean(KEY_FAST_PATH, true))
        private set

    fun updateFastPath(enabled: Boolean) {
        fastPath = enabled
        prefs.edit { putBoolean(KEY_FAST_PATH, enabled) }
    }

    fun updateSharedStorage(enabled: Boolean) {
        sharedStorage = enabled
        prefs.edit { putBoolean(KEY_SHARED_STORAGE, enabled) }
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
        private const val KEY_SHARED_STORAGE = "shared_storage"
        private const val KEY_FAST_PATH = "fast_path"
        private const val KEY_AGENT_MODEL = "agent_model"
        private const val KEY_AGENT_MODE = "agent_permission_mode"
        private const val KEY_AGENT_EFFORT = "agent_effort"
        private const val KEY_BYPASS_WARNED = "agent_bypass_warned"

        /** Model aliases Claude Code takes; null is its default for the account. */
        val AGENT_MODELS: List<String?> = listOf(null, "fable", "opus", "sonnet", "haiku")

        /** The permission modes offered. Bypass mode only where it is allowed ([ChatOptions.bypassAllowed]). */
        val AGENT_MODES = listOf(
            PermissionMode.MANUAL,
            PermissionMode.ACCEPT_EDITS,
            PermissionMode.PLAN,
            PermissionMode.AUTO,
            PermissionMode.BYPASS,
        )

        /** The user's last choices of model, effort and permission mode: what a new conversation starts with. */
        fun chatOptions(context: Context): ChatOptions {
            val prefs = prefs(context)
            return ChatOptions(
                model = prefs.getString(KEY_AGENT_MODEL, null)?.takeIf { it in AGENT_MODELS },
                permissionMode = prefs.getString(KEY_AGENT_MODE, null)?.let(PermissionMode::fromName)?.takeIf { it in AGENT_MODES }
                    ?: PermissionMode.MANUAL,
                effort = prefs.getString(KEY_AGENT_EFFORT, null)?.takeIf { it in ClaudeCode.EFFORTS },
            )
        }

        /** Saves what changed from [previous] to [next] as the last choices; other choices stay. */
        fun saveChatChoices(context: Context, previous: ChatOptions, next: ChatOptions) {
            prefs(context).edit {
                if (next.model != previous.model) {
                    if (next.model in AGENT_MODELS && next.model != null) putString(KEY_AGENT_MODEL, next.model) else remove(KEY_AGENT_MODEL)
                }
                if (next.permissionMode != previous.permissionMode) putString(KEY_AGENT_MODE, next.permissionMode.cliName)
                if (next.effort != previous.effort) {
                    if (next.effort == null) remove(KEY_AGENT_EFFORT) else putString(KEY_AGENT_EFFORT, next.effort)
                }
            }
        }

        /** Whether the user turned shared storage on, for code without an [AppSettings]. */
        fun sharedStorage(context: Context): Boolean = prefs(context).getBoolean(KEY_SHARED_STORAGE, false)

        /** Whether the user has seen the warning about bypass mode ("Accept everything"); it shows once. */
        fun bypassWarned(context: Context): Boolean = prefs(context).getBoolean(KEY_BYPASS_WARNED, false)

        fun setBypassWarned(context: Context) = prefs(context).edit { putBoolean(KEY_BYPASS_WARNED, true) }

        /** Whether the user left the fast path on, for code without an [AppSettings]. */
        fun fastPath(context: Context): Boolean = prefs(context).getBoolean(KEY_FAST_PATH, true)

        private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)
    }
}
