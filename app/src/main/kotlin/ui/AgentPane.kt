package io.github.xlulx.pagurus.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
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
    val installLinux: () -> Unit = {},
    val installAgent: () -> Unit = {},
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
    AgentPane(
        linuxInstalled = linux.state.installedVersion != null,
        linuxBusy = linux.state.busy != null,
        agent = agent.state,
        actions = AgentActions(
            installLinux = linux::install,
            installAgent = agent::install,
            signIn = agent::signIn,
            reopenSignInPage = agent::reopenSignInPage,
            submitCode = agent::submitCode,
            cancelSignIn = agent::cancelSignIn,
        ),
        modifier = modifier,
    )
}

@Composable
fun AgentPane(
    linuxInstalled: Boolean,
    linuxBusy: Boolean,
    agent: AgentUiState,
    actions: AgentActions,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), contentAlignment = Alignment.Center) {
        Card(Modifier.widthIn(max = 520.dp).fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val status = agent.status
                when {
                    !linuxInstalled -> Step(
                        title = stringResource(R.string.agent_needs_linux_title),
                        body = stringResource(R.string.agent_needs_linux),
                    ) {
                        Button(onClick = actions.installLinux, enabled = !linuxBusy) { Text(stringResource(R.string.env_install)) }
                    }
                    agent.busy == AgentBusy.SIGNING_IN -> SigningIn(agent, actions)
                    status == null -> Text(stringResource(R.string.agent_checking), style = MaterialTheme.typography.bodyMedium)
                    !status.installed -> Step(
                        title = stringResource(R.string.agent_install_title),
                        body = stringResource(R.string.agent_install_body),
                    ) {
                        Text(stringResource(R.string.agent_privacy), style = MaterialTheme.typography.bodySmall)
                        Button(onClick = actions.installAgent, enabled = agent.busy == null) { Text(stringResource(R.string.agent_install)) }
                    }
                    !status.signedIn -> Step(
                        title = stringResource(R.string.agent_sign_in_title),
                        body = stringResource(R.string.agent_sign_in_body),
                    ) {
                        Button(onClick = actions.signIn, enabled = agent.busy == null) { Text(stringResource(R.string.agent_sign_in)) }
                    }
                    // Ready: AgentRoute shows the chat instead.
                    else -> Text(stringResource(R.string.agent_checking), style = MaterialTheme.typography.bodyMedium)
                }
                agent.busy?.takeIf { it != AgentBusy.SIGNING_IN }?.let {
                    Text(busyText(it), style = MaterialTheme.typography.bodyMedium)
                }
                agent.downloaded?.takeIf { agent.busy == AgentBusy.INSTALLING }?.let { bytes ->
                    Text(stringResource(R.string.agent_downloaded, bytes / (1024 * 1024)), style = MaterialTheme.typography.bodySmall)
                }
                agent.lastLine?.takeIf { agent.busy != null }?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                agent.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

@Composable
private fun Step(title: String, body: String, actions: @Composable () -> Unit) {
    Text(title, style = MaterialTheme.typography.titleMedium)
    Text(body, style = MaterialTheme.typography.bodyMedium)
    actions()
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
            linuxInstalled = true,
            linuxBusy = false,
            agent = AgentUiState(AgentStatus(true, "2.1.333 (Claude Code)"), AgentBusy.SIGNING_IN, signInUrl = "https://claude.ai/oauth/authorize"),
            actions = AgentActions(),
        )
    }
}
