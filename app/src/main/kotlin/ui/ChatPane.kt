package io.github.xlulx.pagurus.ui

import android.text.format.Formatter
import android.view.InputDevice
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import io.github.xlulx.pagurus.R
import io.github.xlulx.pagurus.agent.AgentEvent
import io.github.xlulx.pagurus.agent.AppTools
import io.github.xlulx.pagurus.agent.Attachments
import io.github.xlulx.pagurus.agent.Block
import io.github.xlulx.pagurus.agent.ChatItem
import io.github.xlulx.pagurus.agent.ChatOptions
import io.github.xlulx.pagurus.agent.ChatState
import io.github.xlulx.pagurus.agent.Conversations
import io.github.xlulx.pagurus.agent.DetailLine
import io.github.xlulx.pagurus.agent.FileLinks
import io.github.xlulx.pagurus.agent.ToolState
import io.github.xlulx.pagurus.agent.ToolSummary
import io.github.xlulx.pagurus.ui.theme.PagurusTheme
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun ChatPane(
    state: ChatState,
    actions: ChatActions,
    modifier: Modifier = Modifier,
    draft: String = "",
    attachments: List<String> = emptyList(),
    attaching: Boolean = false,
    conversations: ConversationList = ConversationList(),
    atLimit: Boolean = false,
    options: ChatOptions = ChatOptions(),
    usage: AccountUsage? = null,
    warnBeforeBypass: Boolean = false,
) {
    var listing by rememberSaveable { mutableStateOf(false) }
    var optionsOpen by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(listing) {
        if (listing) actions.refreshConversations()
    }
    BackHandler(enabled = listing) { listing = false }
    val items = state.topLevel
    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).imePadding()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 8.dp, end = 4.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (listing) {
                Text(
                    stringResource(R.string.chat_conversations),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                )
                IconButton(onClick = { listing = false }) {
                    Icon(painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.chat_close_conversations))
                }
            } else {
                var headingHeight by remember { mutableIntStateOf(0) }
                Box(Modifier.weight(1f).onSizeChanged { headingHeight = it.height }) {
                    ChatHeading(state, options, Modifier.fillMaxWidth()) { optionsOpen = true }
                    if (optionsOpen) {
                        HeaderPanel(headingHeight, Alignment.TopStart, onDismiss = { optionsOpen = false }) {
                            ChatOptionsPanel(options, actions.setOptions, warnBeforeBypass)
                        }
                    }
                }
                UsageButton(usage, state.context)
                ChatMenu(
                    newChatEnabled = items.isNotEmpty(),
                    onNewChat = actions.newChat,
                    onConversations = { listing = true },
                )
            }
        }
        if (listing) {
            ConversationsScreen(
                conversations,
                openId = state.sessionId,
                onOpen = {
                    listing = false
                    actions.openConversation(it)
                },
                onRename = actions.renameConversation,
                onDelete = actions.deleteConversation,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
            return@Column
        }
        if (items.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                EmptyChat(options.permissionMode, onSuggestion = actions.editDraft)
            }
        } else {
            ChatList(state, items, actions, Modifier.weight(1f).fillMaxWidth())
        }
        // The bar's room is always there, so that the chat does not move when a turn starts or ends.
        Box(Modifier.fillMaxWidth().height(4.dp)) {
            if (state.working) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        state.rateLimited?.let { limit ->
            val time = limit.resetsAtEpochSeconds?.let { DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it * 1000)) }
            Text(
                if (time != null) stringResource(R.string.chat_rate_limited, time) else stringResource(R.string.chat_rate_limited_no_time),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        if (state.tasks.isNotEmpty()) TaskStrip(state.tasks)
        if (atLimit) {
            Text(
                pluralStringResource(R.plurals.chat_at_limit, Conversations.MAX_WORKING, Conversations.MAX_WORKING),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        val request = state.permissions.firstOrNull()
        if (request != null) {
            PermissionCard(request, waiting = state.permissions.size - 1, actions = actions)
        } else {
            MessageBox(draft, attachments, attaching, working = state.working, canStart = !atLimit, actions = actions)
        }
    }
}

/**
 * A sent message slides to the top; the room below the last turn shrinks as the reply grows, so nothing above
 * moves. No following past the screen (↓ instead).
 */
@Composable
private fun ChatList(state: ChatState, items: List<ChatItem>, actions: ChatActions, modifier: Modifier = Modifier) {
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val spacing = with(density) { ENTRY_SPACING.roundToPx() }
    val padding = with(density) { LIST_PADDING.roundToPx() }
    val heights = remember { mutableStateMapOf<String, Int>() }
    val track = remember { ListTrack() }
    val lastSent = items.lastOrNull { it is ChatItem.UserMessage && !it.sentWhileWorking }?.key
    if (track.fresh) {
        track.fresh = false
        track.session = state.sessionId
        track.lastSent = lastSent
        if (state.working && lastSent != null) track.pinned = lastSent else list.requestScrollToItem(items.size)
    } else if (state.sessionId != track.session) {
        // A new conversation getting its id is the same one; any other change is another conversation.
        val same = track.session == null && lastSent == track.lastSent
        track.session = state.sessionId
        if (!same) {
            track.lastSent = lastSent
            track.pinned = null
            list.requestScrollToItem(items.size)
        }
    }
    if (lastSent != track.lastSent) {
        track.lastSent = lastSent
        track.pinned = lastSent
    }
    val pinned = track.pinned
    BoxWithConstraints(modifier) {
        val viewport = constraints.maxHeight
        val room = if (pinned == null) {
            0
        } else {
            val from = items.indexOfFirst { it.key == pinned }
            if (from < 0) {
                0
            } else {
                val tail = items.subList(from, items.size).sumOf { heights[it.key] ?: 0 } + spacing * (items.size - from)
                (viewport - 2 * padding - tail).coerceAtLeast(0)
            }
        }
        // The chat got shorter (keyboard) while its end showed: keep the end in view. Jumping to the end instead
        // moved a pinned turn up past the list's padding.
        if (viewport != track.viewport) {
            val scroll = (track.viewport - viewport) - (track.room - room)
            if (track.viewport != 0 && track.atEnd && scroll > 0) {
                Snapshot.withoutReadObservation {
                    list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset + scroll)
                }
            }
            track.viewport = viewport
        }
        track.room = room
        val atEnd by remember { derivedStateOf { !list.canScrollForward } }
        track.atEnd = atEnd
        // Real content below the screen (not just the room below the last turn).
        val below by remember(items.size) {
            derivedStateOf {
                val info = list.layoutInfo
                val last = info.visibleItemsInfo.firstOrNull { it.index == items.lastIndex }
                if (last == null) info.visibleItemsInfo.none { it.index > items.lastIndex } else last.offset + last.size > info.viewportEndOffset - info.afterContentPadding + 1
            }
        }
        var unseen by remember { mutableStateOf(false) }
        val lastSize = (items.lastOrNull() as? ChatItem.AssistantText)?.text?.length ?: 0
        LaunchedEffect(items.size, lastSize, state.permissions.size) {
            if (below) unseen = true
        }
        LaunchedEffect(below) {
            if (!below) unseen = false
        }
        LaunchedEffect(pinned) {
            val index = items.indexOfFirst { it.key == pinned }
            if (pinned != null && index >= 0) {
                // Once it and the room below it are laid out.
                withFrameNanos { }
                list.animateScrollToItem(index)
            }
        }
        val focus = LocalFocusManager.current
        LazyColumn(
            state = list,
            // A touch on the chat leaves the message box, so the keyboard does not come back after another app.
            modifier = Modifier.fillMaxSize().pointerInput(focus) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    focus.clearFocus()
                }
            },
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = LIST_PADDING),
            verticalArrangement = Arrangement.spacedBy(ENTRY_SPACING),
        ) {
            val lastQueued = state.queued.lastOrNull()?.key
            val copies = turnCopies(items, state.working)
            items(items, key = { it.key }, contentType = { it::class }) { item ->
                // New entries fade in; nothing slides, so entries never overlap while a reply grows.
                Box(
                    Modifier
                        .animateItem(fadeInSpec = tween(ENTRY_FADE_MS), placementSpec = null, fadeOutSpec = null)
                        .onSizeChanged { heights[item.key] = it.height },
                ) {
                    ChatEntry(item, actions, sendNow = if (item.key == lastQueued) actions.sendNow else null, copy = copies[item.key])
                }
            }
            item(key = ROOM_KEY, contentType = ROOM_KEY) {
                Spacer(Modifier.height(with(density) { room.toDp() }))
            }
        }
        if (below) {
            ScrollToEndButton(
                unseen = unseen,
                onClick = {
                    unseen = false
                    scope.launch { list.animateScrollToItem(items.size) }
                },
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp),
            )
        }
    }
}

private class ListTrack {
    var fresh = true
    var session: String? = null
    var lastSent: String? = null
    var pinned: String? = null
    var viewport = 0
    var room = 0
    var atEnd = true
}

private const val ROOM_KEY = "room-below-last-turn"
private val ENTRY_SPACING = 6.dp
private val LIST_PADDING = 8.dp
private const val ENTRY_FADE_MS = 220

@Composable
private fun ScrollToEndButton(unseen: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(modifier) {
        SmallFloatingActionButton(
            onClick = onClick,
            shape = CircleShape,
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Icon(painterResource(R.drawable.ic_arrow_downward), contentDescription = stringResource(R.string.chat_scroll_to_end))
        }
        if (unseen) {
            Box(Modifier.align(Alignment.TopEnd).size(10.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
        }
    }
}

@Composable
private fun ChatHeading(state: ChatState, options: ChatOptions, modifier: Modifier, onClick: () -> Unit) {
    val description = stringResource(R.string.chat_options)
    Column(
        modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClickLabel = description, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                modelLabel(options.model, state.model) ?: stringResource(R.string.chat_options_default),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Icon(painterResource(R.drawable.ic_arrow_drop_down), contentDescription = description)
        }
        val effort = options.effort
        Text(
            listOfNotNull(effort?.let { effortName(it) }, modeName(options.permissionMode)).joinToString(" · "),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

internal fun turnCopies(items: List<ChatItem>, working: Boolean): Map<String, String> {
    val copies = mutableMapOf<String, String>()
    val turns = mutableListOf<MutableList<ChatItem.AssistantText>>(mutableListOf())
    for (item in items) {
        when (item) {
            // A message sent while the agent worked joins the turn in progress; it does not start one.
            is ChatItem.UserMessage -> if (!item.sentWhileWorking) turns += mutableListOf<ChatItem.AssistantText>()
            is ChatItem.AssistantText -> turns.last() += item
            else -> {}
        }
    }
    for ((index, texts) in turns.withIndex()) {
        if (texts.isEmpty() || (working && index == turns.lastIndex)) continue
        copies[texts.last().key] = texts.joinToString("\n\n") { it.text.trim() }
    }
    return copies
}

@Composable
private fun ChatEntry(item: ChatItem, actions: ChatActions, sendNow: (() -> Unit)? = null, copy: String? = null) {
    when (item) {
        is ChatItem.UserMessage -> Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
            val (text, files) = remember(item.text) { Attachments.split(item.text) }
            val faded = Modifier.alpha(if (item.queued) 0.55f else 1f)
            if (text.isNotBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.widthIn(max = 560.dp).padding(start = 40.dp).then(faded),
                ) {
                    SelectionContainer {
                        Text(text, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            if (files.isNotEmpty()) {
                if (text.isNotBlank()) Spacer(Modifier.height(4.dp))
                AttachedFiles(files, actions, Modifier.padding(start = 40.dp).then(faded))
            }
            if (item.queued) QueuedLine(sendNow)
        }
        is ChatItem.AssistantText -> Column(Modifier.fillMaxWidth()) {
            val links = LocalUriHandler.current
            val files = remember(links, actions) {
                object : UriHandler {
                    override fun openUri(uri: String) {
                        val path = FileLinks.guestPath(uri)
                        if (path != null) actions.openFile(path) else links.openUri(uri)
                    }
                }
            }
            CompositionLocalProvider(LocalUriHandler provides files) {
                SelectionContainer {
                    MarkdownReply(item.text, item.streaming, Modifier.fillMaxWidth().padding(horizontal = 4.dp))
                }
            }
            if (!item.streaming) {
                for (path in remember(item.text) { FileLinks.paths(item.text) }) FileCard(path, actions)
            }
            if (copy != null) CopyButton(copy)
        }
        is ChatItem.Thinking -> ThinkingEntry(item)
        is ChatItem.ToolCall -> ToolCard(item)
        is ChatItem.Notice -> Text(
            item.text,
            style = MaterialTheme.typography.bodySmall,
            color = if (item.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
        )
    }
}

@Composable
private fun ThinkingEntry(item: ChatItem.Thinking) {
    var open by rememberSaveable(item.key) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 4.dp, vertical = 2.dp).animateContentSize()) {
        Text(
            (if (open) "▾ " else "▸ ") + stringResource(R.string.chat_thinking) + if (item.streaming) "…" else "",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (open && item.text.isNotBlank()) {
            Text(
                item.text,
                style = MaterialTheme.typography.bodySmall.copy(fontStyle = FontStyle.Italic),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ToolCard(item: ChatItem.ToolCall) {
    var open by rememberSaveable(item.key) { mutableStateOf(false) }
    val details = remember(item.input, item.output) { ToolSummary.details(item.name, item.input, item.output) }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth().animateContentSize(),
    ) {
        Row(
            Modifier.fillMaxWidth().clickable(enabled = details.isNotEmpty()) { open = !open }.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(if (details.isEmpty()) " " else if (open) "▾" else "▸", style = MaterialTheme.typography.labelMedium)
            Text(ToolSummary.title(item.name), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            Text(
                ToolSummary.target(item.name, item.input).orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            ToolStateMark(item.state)
        }
        if (open) {
            HorizontalDivider()
            Box {
                DetailLines(details, Modifier.heightIn(max = 360.dp).padding(start = 10.dp, end = 40.dp, top = 10.dp, bottom = 10.dp))
                CopyButton(details.joinToString("\n") { it.text }, Modifier.align(Alignment.TopEnd))
            }
        }
    }
}

@Composable
private fun ToolStateMark(state: ToolState) {
    when (state) {
        ToolState.RUNNING -> CircularProgressIndicator(
            strokeWidth = 2.dp,
            modifier = Modifier.size(14.dp).semantics { contentDescription = "running" },
        )
        ToolState.DONE -> Text("✓", color = MaterialTheme.colorScheme.primary)
        ToolState.FAILED -> Text("✗ " + stringResource(R.string.chat_tool_failed), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
        ToolState.DENIED -> Text("⊘ " + stringResource(R.string.chat_tool_denied), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun DetailLines(lines: List<DetailLine>, modifier: Modifier = Modifier) {
    val added = Color(0xFF2E7D32)
    val removed = MaterialTheme.colorScheme.error
    SelectionContainer(modifier.verticalScroll(rememberScrollState())) {
        Column(Modifier.horizontalScroll(rememberScrollState())) {
            for (line in lines) {
                Text(
                    line.text,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                    softWrap = false,
                    color = when (line.kind) {
                        DetailLine.Kind.ADDED -> added
                        DetailLine.Kind.REMOVED -> removed
                        DetailLine.Kind.COMMAND -> MaterialTheme.colorScheme.primary
                        DetailLine.Kind.PLAIN -> MaterialTheme.colorScheme.onSurface
                    },
                )
            }
        }
    }
}

@Composable
private fun PermissionCard(request: AgentEvent.PermissionRequest, waiting: Int, actions: ChatActions) {
    var denying by rememberSaveable(request.requestId) { mutableStateOf(false) }
    var reason by rememberSaveable(request.requestId) { mutableStateOf("") }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = Modifier.fillMaxWidth().padding(8.dp),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.chat_permission_title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (waiting > 0) Text(pluralStringResource(R.plurals.chat_permission_more, waiting, waiting), style = MaterialTheme.typography.labelSmall)
            }
            Text(ToolSummary.title(request.toolName), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            request.description?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            val preview = remember(request.requestId) { permissionPreview(request.toolName, request.input) }
            if (preview.isNotEmpty()) {
                Surface(color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                    DetailLines(preview, Modifier.heightIn(max = 200.dp).padding(8.dp))
                }
            }
            if (denying) {
                OutlinedTextField(
                    value = reason,
                    onValueChange = { reason = it },
                    label = { Text(stringResource(R.string.chat_deny_reason)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { actions.deny(request, reason) }) { Text(stringResource(R.string.chat_deny_confirm)) }
                    TextButton(onClick = { denying = false }) { Text(stringResource(R.string.agent_sign_in_cancel)) }
                }
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { actions.allow(request) }) { Text(stringResource(R.string.chat_allow)) }
                    // The app's own tools (device control) are approved one call at a time.
                    if (!request.toolName.startsWith(AppTools.qualifiedName(""))) {
                        OutlinedButton(onClick = { actions.allowForSession(request) }) { Text(stringResource(R.string.chat_allow_session)) }
                    }
                    TextButton(onClick = { denying = true }) { Text(stringResource(R.string.chat_deny)) }
                }
            }
        }
    }
}

internal fun permissionPreview(toolName: String, input: JSONObject): List<DetailLine> = when (toolName) {
    "Bash", AppTools.qualifiedName(DeviceTool.NAME) -> input.optString("command").lines().map { DetailLine("$ $it", DetailLine.Kind.COMMAND) }
    "Edit", "MultiEdit", "Write" -> buildList {
        input.optString("file_path").takeIf { it.isNotEmpty() }?.let { add(DetailLine(it, DetailLine.Kind.PLAIN)) }
        addAll(ToolSummary.details(toolName, input, null).take(PREVIEW_LINES))
    }
    else -> ToolSummary.target(toolName, input)?.let { listOf(DetailLine(it, DetailLine.Kind.PLAIN)) }
        ?: input.toString(2).lines().take(PREVIEW_LINES).map { DetailLine(it, DetailLine.Kind.PLAIN) }
}

private const val PREVIEW_LINES = 40

@Composable
private fun QueuedLine(sendNow: (() -> Unit)?) {
    Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.chat_queued),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (sendNow != null) {
            Text(" · ", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                stringResource(R.string.chat_send_now),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clickable(role = Role.Button, onClick = sendNow).padding(vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun MessageBox(
    text: String,
    attachments: List<String>,
    attaching: Boolean,
    working: Boolean,
    canStart: Boolean,
    actions: ChatActions,
) {
    val empty = text.isBlank() && attachments.isEmpty()
    val stop = working && empty && !attaching
    // A working conversation takes queued messages even at the limit.
    val canSend = !empty && !attaching && (working || canStart)
    val send = {
        if (canSend) {
            actions.send(text)
            actions.editDraft("")
        }
    }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Column {
            if (attachments.isNotEmpty()) {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    attachments.forEachIndexed { index, name ->
                        val remove = stringResource(R.string.chat_attachment_remove, name)
                        InputChip(
                            selected = false,
                            onClick = { actions.removeAttachment(index) },
                            enabled = !attaching,
                            label = {
                                Text(name, Modifier.widthIn(max = 200.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            },
                            trailingIcon = { Icon(painterResource(R.drawable.ic_close), remove, Modifier.size(18.dp)) },
                        )
                    }
                }
            }
            Row(Modifier.padding(start = 4.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.Bottom) {
                IconButton(onClick = actions.attach, enabled = !attaching, modifier = Modifier.size(40.dp)) {
                    Icon(painterResource(R.drawable.ic_attach_file), stringResource(R.string.chat_attach), Modifier.size(22.dp))
                }
                Spacer(Modifier.width(4.dp))
                BasicTextField(
                    value = text,
                    onValueChange = actions.editDraft,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    maxLines = 6,
                    modifier = Modifier
                        .weight(1f)
                        .padding(vertical = 10.dp)
                        .onPreviewKeyEvent { event ->
                            val enter = event.type == KeyEventType.KeyDown && event.key == Key.Enter
                            if (enter && sendsOnEnter(event.isShiftPressed, isPhysicalKeyboard(event.nativeKeyEvent))) {
                                send()
                                true
                            } else {
                                false
                            }
                        },
                    decorationBox = { field ->
                        Box {
                            if (text.isEmpty()) {
                                Text(stringResource(R.string.chat_hint), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            field()
                        }
                    },
                )
                Spacer(Modifier.width(8.dp))
                FilledIconButton(
                    onClick = if (stop) actions.stop else send,
                    enabled = stop || canSend,
                    modifier = Modifier.size(40.dp),
                ) {
                    if (attaching) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(
                            painterResource(if (stop) R.drawable.ic_stop else R.drawable.ic_arrow_upward),
                            contentDescription = stringResource(if (stop) R.string.chat_stop else R.string.chat_send),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }
}

/** The files a message came with, each opening on a tap. */
@Composable
private fun AttachedFiles(paths: List<String>, actions: ChatActions, modifier: Modifier = Modifier) {
    FlowRow(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for (path in paths) {
            Surface(
                onClick = { actions.openFile(path) },
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(12.dp),
            ) {
                Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(R.drawable.ic_draft), null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        path.substringAfterLast('/'),
                        Modifier.widthIn(max = 220.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** A file the agent linked: its name and size, and buttons to open, share or save it. */
@Composable
private fun FileCard(path: String, actions: ChatActions) {
    val size by produceState<Long?>(null, path) { value = withContext(Dispatchers.IO) { actions.fileSize(path) } }
    val name = path.substringAfterLast('/')
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    ) {
        Row(Modifier.padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ic_draft), null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    size?.let { Formatter.formatShortFileSize(LocalContext.current, it) } ?: stringResource(R.string.file_missing),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val enabled = size != null
            IconButton(onClick = { actions.openFile(path) }, enabled = enabled) {
                Icon(painterResource(R.drawable.ic_open_in_new), stringResource(R.string.file_open), Modifier.size(20.dp))
            }
            IconButton(onClick = { actions.shareFile(path) }, enabled = enabled) {
                Icon(painterResource(R.drawable.ic_share), stringResource(R.string.file_share), Modifier.size(20.dp))
            }
            IconButton(onClick = { actions.saveFile(path) }, enabled = enabled) {
                Icon(painterResource(R.drawable.ic_download), stringResource(R.string.file_save), Modifier.size(20.dp))
            }
        }
    }
}

/** A physical keyboard's Enter sends and Shift+Enter breaks; the on-screen Enter always breaks. */
internal fun sendsOnEnter(shift: Boolean, physicalKeyboard: Boolean): Boolean = physicalKeyboard && !shift

private fun isPhysicalKeyboard(event: android.view.KeyEvent): Boolean =
    InputDevice.getDevice(event.deviceId)?.let { !it.isVirtual } ?: false

internal fun sampleChat(): ChatState {
    val bash = JSONObject().put("command", "npm test").put("description", "Run the tests")
    val edit = JSONObject().put("file_path", "/root/sum/src/sum.js").put("old_string", "return a - b").put("new_string", "return a + b")
    var state = ChatState().userSent("The tests fail, can you fix them?")
    for (event in listOf(
        AgentEvent.SessionStarted("s1", "claude-sonnet-5-5", null, "/root", "2.1.333"),
        AgentEvent.AssistantMessage("m1", listOf(Block.Text("Running the tests.")), null),
        AgentEvent.AssistantMessage("m1", listOf(Block.ToolUse("t1", "Bash", bash)), null),
        AgentEvent.ToolResult("t1", "FAIL src/sum.test.js\n  ✕ adds 1 + 2 to equal 3 (3 ms)\nTests: 1 failed, 1 total", true, null),
        AgentEvent.AssistantMessage("m2", listOf(Block.Thinking("sum subtracts instead of adding.")), null),
        AgentEvent.AssistantMessage("m2", listOf(Block.Text("`sum` subtracts. Fixing it.")), null),
        AgentEvent.AssistantMessage("m2", listOf(Block.ToolUse("t2", "Edit", edit)), null),
        AgentEvent.ToolResult("t2", "The file /root/sum/src/sum.js has been updated.", false, null),
        AgentEvent.AssistantMessage("m3", listOf(Block.ToolUse("t3", "Bash", bash)), null),
        AgentEvent.PermissionRequest("r1", "Bash", "t3", bash, "Run the tests", null),
    )) {
        state = state.reduce(event)
    }
    return state
}

internal fun markdownChat(): ChatState {
    val reply = """
        |Found it: `sum` subtracts instead of adding.
        |
        |### What I changed
        |
        |1. Fixed **sum()** in `src/sum.js`
        |2. Ran the tests again: *all pass*
        |
        |```js
        |function sum(a, b) {
        |  return a + b
        |}
        |```
        |
        || Test | Result |
        ||---|---|
        || adds 1 + 2 | passed |
        || adds -1 + 1 | passed |
        |
        |See [the docs](https://example.com) for more.
    """.trimMargin()
    var state = ChatState().userSent("The tests fail, can you fix them?")
    for (event in listOf(
        AgentEvent.SessionStarted("s1", "claude-sonnet-5-5", null, "/root", "2.1.333"),
        AgentEvent.UserReplayed("The tests fail, can you fix them?"),
        AgentEvent.AssistantMessage("m1", listOf(Block.Text("Running the tests.")), null),
        AgentEvent.AssistantMessage("m1", listOf(Block.ToolUse("t1", "Bash", JSONObject().put("command", "npm test"))), null),
        AgentEvent.ToolResult("t1", "Tests: 2 passed, 2 total", false, null),
        AgentEvent.AssistantMessage("m2", listOf(Block.Text(reply)), null),
        AgentEvent.TurnEnded("success", false, null, "s1", 1),
    )) {
        state = state.reduce(event)
    }
    return state
}

@Preview(widthDp = 420, heightDp = 760)
@Composable
private fun ChatPanePreview() {
    PagurusTheme { Surface { ChatPane(sampleChat(), ChatActions()) } }
}
