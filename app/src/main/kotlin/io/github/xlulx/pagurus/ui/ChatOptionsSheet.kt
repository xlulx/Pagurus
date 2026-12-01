package io.github.xlulx.pagurus.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.xlulx.pagurus.R
import io.github.xlulx.pagurus.agent.ChatOptions
import io.github.xlulx.pagurus.agent.ClaudeCode
import io.github.xlulx.pagurus.agent.PermissionMode

/**
 * The model, effort and permission mode of the conversation on screen, in
 * one bottom sheet opened from the chat header. Each choice applies at once
 * ([onChange]); the effort from the next message.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatOptionsSheet(options: ChatOptions, onChange: (ChatOptions) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            SheetHeading(stringResource(R.string.chat_options_model), stringResource(R.string.chat_options_model_hint))
            val chosen = modelChoice(options.model)
            for (model in AppSettings.AGENT_MODELS) {
                RadioRow(modelName(model), hint = null, selected = model == chosen) { onChange(options.copy(model = model)) }
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))

            SheetHeading(stringResource(R.string.chat_options_effort), stringResource(R.string.chat_options_effort_hint))
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (effort in listOf(null) + ClaudeCode.EFFORTS) {
                    FilterChip(
                        selected = options.effort == effort,
                        onClick = { onChange(options.copy(effort = effort)) },
                        label = { Text(effortName(effort)) },
                    )
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))

            SheetHeading(stringResource(R.string.chat_options_permissions), hint = null)
            for (mode in AppSettings.AGENT_MODES) {
                RadioRow(modeName(mode), modeHint(mode), selected = mode == options.permissionMode) {
                    onChange(options.copy(permissionMode = mode))
                }
            }
        }
    }
}

@Composable
private fun SheetHeading(title: String, hint: String?) {
    Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        if (hint != null) {
            Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun RadioRow(name: String, hint: String?, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .padding(horizontal = 12.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(12.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge)
            if (hint != null) {
                Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * Which of [AppSettings.AGENT_MODELS] [model] is: an alias as it is, a full
 * name (from a transcript) by the alias it contains.
 */
internal fun modelChoice(model: String?): String? = when {
    model == null || model in AppSettings.AGENT_MODELS -> model
    else -> AppSettings.AGENT_MODELS.firstOrNull { it != null && model.contains(it) }
}

/**
 * The model for the chat header: the alias chosen ("Sonnet"), a full name
 * made readable ("claude-sonnet-5-5" → "Sonnet 5.5"), or null for Claude
 * Code's default with nothing reported yet.
 */
internal fun modelLabel(chosen: String?, reported: String?): String? {
    val model = chosen ?: reported ?: return null
    if (model in AppSettings.AGENT_MODELS) return model.replaceFirstChar { it.uppercase() }
    // e.g. "claude-opus-5-5[1m]": the context window suffix is not part of the name.
    val parts = model.substringBefore('[').removePrefix("claude-").split('-')
    val family = parts.first()
    val version = parts.drop(1).takeWhile { part -> part.all { it.isDigit() } }
    if (family.isEmpty() || family.any { it.isDigit() } || version.isEmpty()) return model
    return family.replaceFirstChar { it.uppercase() } + " " + version.joinToString(".")
}

@Composable
internal fun modelName(model: String?): String =
    model?.replaceFirstChar { it.uppercase() } ?: stringResource(R.string.chat_options_default)

@Composable
internal fun effortName(effort: String?): String = stringResource(
    when (effort) {
        "low" -> R.string.effort_low
        "medium" -> R.string.effort_medium
        "high" -> R.string.effort_high
        "xhigh" -> R.string.effort_xhigh
        "max" -> R.string.effort_max
        else -> R.string.chat_options_default
    },
)

@Composable
internal fun modeName(mode: PermissionMode): String = stringResource(
    when (mode) {
        PermissionMode.ACCEPT_EDITS -> R.string.mode_accept_edits
        PermissionMode.PLAN -> R.string.mode_plan
        PermissionMode.AUTO -> R.string.mode_auto
        else -> R.string.mode_manual
    },
)

@Composable
internal fun modeHint(mode: PermissionMode): String = stringResource(
    when (mode) {
        PermissionMode.ACCEPT_EDITS -> R.string.mode_accept_edits_hint
        PermissionMode.PLAN -> R.string.mode_plan_hint
        PermissionMode.AUTO -> R.string.mode_auto_hint
        else -> R.string.mode_manual_hint
    },
)
