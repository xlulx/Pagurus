package io.github.xlulx.pagurus.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import io.github.xlulx.pagurus.R
import io.github.xlulx.pagurus.agent.AgentStatus
import io.github.xlulx.pagurus.ui.theme.PagurusTheme

/** No-ops by default, for previews. */
data class AgentActions(
    val installAgent: () -> Unit = {},
    val stopInstall: () -> Unit = {},
    val signIn: () -> Unit = {},
    val reopenSignInPage: () -> Unit = {},
    val submitCode: (String) -> Unit = {},
    val cancelSignIn: () -> Unit = {},
)

@Composable
fun AgentRoute(linux: LinuxController, agent: AgentController, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val status = agent.state.status
    if (linux.state.installedVersion != null && status != null && status.installed && status.signedIn) {
        val chat = remember { ChatController.get(context) }
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
            chat.addAttachments(it)
        }
        var saving by rememberSaveable { mutableStateOf<String?>(null) }
        val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
            val path = saving
            if (uri != null && path != null) chat.saveFile(path, uri)
            saving = null
        }
        val actions = remember(chat) {
            chat.actions.copy(
                attach = { picker.launch(arrayOf("*/*")) },
                saveFile = { path -> saving = path; saver.launch(path.substringAfterLast('/')) },
            )
        }
        ChatPane(
            chat.state,
            actions,
            modifier,
            draft = chat.draft,
            attachments = chat.pendingAttachments.map { it.name },
            attaching = chat.attaching,
            conversations = chat.conversationList,
            atLimit = chat.atLimit,
            hasSpare = chat.hasSpare,
            options = chat.options,
            usage = chat.usage,
            warnBeforeBypass = !chat.bypassWarned,
        )
        return
    }
    if (linux.state.installedVersion == null) {
        LaunchPage(modifier) {
            InstallLinux(stringResource(R.string.nav_chat), linux.state, linux.actions, it, stringResource(R.string.agent_needs_linux))
        }
        return
    }
    AgentPane(
        agent = agent.state,
        actions = AgentActions(
            installAgent = agent::install,
            stopInstall = agent::stopInstall,
            signIn = agent::signIn,
            reopenSignInPage = agent::reopenSignInPage,
            submitCode = agent::submitCode,
            cancelSignIn = agent::cancelSignIn,
        ),
        modifier = modifier,
    )
}

/** The agent's setup, once Linux is there: install, then sign in. */
@Composable
fun AgentPane(agent: AgentUiState, actions: AgentActions, modifier: Modifier = Modifier) {
    LaunchPage(modifier) { width ->
        val status = agent.status
        val installing = agent.busy == AgentBusy.INSTALLING
        val signingIn = agent.busy == AgentBusy.SIGNING_IN
        val button = when {
            status == null || signingIn -> null
            !status.installed -> LaunchButton(stringResource(R.string.agent_install), R.drawable.ic_download, actions.installAgent, agent.busy == null)
            !status.signedIn -> LaunchButton(stringResource(R.string.agent_sign_in), R.drawable.ic_smart_toy, actions.signIn, agent.busy == null)
            else -> null
        }
        val percent = agentInstallPercent(agent)
        LaunchPanel(
            title = stringResource(R.string.nav_chat),
            button = button,
            modifier = width,
            progress = if (installing) {
                LaunchProgress(
                    percent?.let { stringResource(R.string.install_progress, it) } ?: stringResource(R.string.agent_installing),
                    percent ?: 0,
                    R.drawable.ic_download,
                )
            } else {
                null
            },
            stop = if (installing) LaunchStop(stringResource(R.string.install_stop), actions.stopInstall) else null,
        ) {
            val muted = MaterialTheme.colorScheme.onSurfaceVariant
            when {
                signingIn -> SigningIn(agent, actions)
                status == null -> Text(stringResource(R.string.agent_checking), style = MaterialTheme.typography.bodyMedium, color = muted)
                !status.installed -> {
                    Text(stringResource(R.string.agent_install_body), style = MaterialTheme.typography.bodyMedium, color = muted)
                    Text(stringResource(R.string.agent_privacy), style = MaterialTheme.typography.bodySmall, color = muted)
                }
                !status.signedIn -> Text(stringResource(R.string.agent_sign_in_body), style = MaterialTheme.typography.bodyMedium, color = muted)
                // Ready: AgentRoute shows the chat instead.
                else -> Text(stringResource(R.string.agent_checking), style = MaterialTheme.typography.bodyMedium, color = muted)
            }
            agent.busy?.takeIf { it != AgentBusy.SIGNING_IN && it != AgentBusy.INSTALLING }?.let {
                Text(busyText(it), style = MaterialTheme.typography.bodyMedium)
            }
            agent.lastLine?.takeIf { agent.busy != null }?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            agent.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

/** Null while the installer's size is not known: then the bar shows no figure. */
internal fun agentInstallPercent(agent: AgentUiState): Int? {
    val total = agent.downloadTotal?.takeIf { it > 0 } ?: return null
    // The installer still checks and places it once downloaded: 100 only once it is done.
    return ((agent.downloaded ?: 0) * 100 / total).toInt().coerceIn(0, 99)
}

@Composable
private fun SigningIn(agent: AgentUiState, actions: AgentActions) {
    var code by rememberSaveable { mutableStateOf("") }
    Text(stringResource(R.string.agent_sign_in_title), style = MaterialTheme.typography.titleMedium)
    Text(
        stringResource(if (agent.signInUrl == null) R.string.agent_sign_in_starting else R.string.agent_sign_in_waiting),
        style = MaterialTheme.typography.bodyMedium,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = actions.reopenSignInPage, enabled = agent.signInUrl != null) {
            Text(stringResource(R.string.agent_sign_in_reopen))
        }
        TextButton(onClick = actions.cancelSignIn) { Text(stringResource(R.string.agent_sign_in_cancel)) }
    }
    Text(stringResource(R.string.agent_code_hint), style = MaterialTheme.typography.bodySmall)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = code,
            onValueChange = { code = it },
            label = { Text(stringResource(R.string.agent_code)) },
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        Button(onClick = { actions.submitCode(code); code = "" }, enabled = code.isNotBlank()) {
            Text(stringResource(R.string.agent_code_submit))
        }
    }
}

@Composable
internal fun busyText(busy: AgentBusy): String = when (busy) {
    AgentBusy.CHECKING -> stringResource(R.string.agent_checking)
    AgentBusy.INSTALLING -> stringResource(R.string.agent_installing)
    AgentBusy.SIGNING_IN -> stringResource(R.string.agent_sign_in_waiting)
    AgentBusy.SIGNING_OUT -> stringResource(R.string.agent_signing_out)
}

@Preview(widthDp = 420, heightDp = 640)
@Composable
private fun AgentPaneSignInPreview() {
    PagurusTheme {
        AgentPane(
            agent = AgentUiState(AgentStatus(true, "2.1.333 (Claude Code)"), AgentBusy.SIGNING_IN, signInUrl = "https://claude.ai/oauth/authorize"),
            actions = AgentActions(),
        )
    }
}
