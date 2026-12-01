package io.github.xlulx.pagurus.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.xlulx.pagurus.R
import io.github.xlulx.pagurus.agent.ConversationStatus
import io.github.xlulx.pagurus.agent.SessionSummary
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** How the side menu groups conversations by their last activity. */
enum class DateGroup { TODAY, YESTERDAY, PREVIOUS_7_DAYS, OLDER }

/** [items] (most recent first) in date groups, in order; empty groups are left out. */
internal fun conversationGroups(
    items: List<SessionSummary>,
    now: Long = System.currentTimeMillis(),
    zone: ZoneId = ZoneId.systemDefault(),
): List<Pair<DateGroup, List<SessionSummary>>> {
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    fun group(item: SessionSummary): DateGroup {
        val day: LocalDate = Instant.ofEpochMilli(item.lastActivity).atZone(zone).toLocalDate()
        return when {
            !day.isBefore(today) -> DateGroup.TODAY
            day == today.minusDays(1) -> DateGroup.YESTERDAY
            !day.isBefore(today.minusDays(7)) -> DateGroup.PREVIOUS_7_DAYS
            else -> DateGroup.OLDER
        }
    }
    return items.groupBy(::group).toSortedMap().map { (group, list) -> group to list }
}

/**
 * The side menu of the chat: "New chat", then the conversations grouped by
 * date, the open one highlighted, each with its status. A long press on one
 * offers to rename or delete it, unless the agent works in it.
 */
@Composable
fun ConversationDrawer(
    list: ConversationList,
    openId: String?,
    onNewChat: () -> Unit,
    onOpen: (String) -> Unit,
    onRename: (String, String) -> Unit = { _, _ -> },
    onDelete: (String) -> Unit = {},
) {
    var renaming by remember { mutableStateOf<SessionSummary?>(null) }
    var deleting by remember { mutableStateOf<SessionSummary?>(null) }
    renaming?.let { item ->
        RenameDialog(item.title, onDismiss = { renaming = null }) { title ->
            renaming = null
            onRename(item.id, title)
        }
    }
    deleting?.let { item ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.chat_delete_title)) },
            text = { Text(stringResource(R.string.chat_delete_text, item.title)) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    onDelete(item.id)
                }) { Text(stringResource(R.string.chat_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    ModalDrawerSheet(Modifier.padding(end = 48.dp)) {
        NavigationDrawerItem(
            icon = { Icon(painterResource(R.drawable.ic_edit_square), contentDescription = null) },
            label = { Text(stringResource(R.string.chat_new)) },
            selected = false,
            onClick = onNewChat,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        )
        if (list.items.isEmpty()) {
            Text(
                stringResource(R.string.chat_no_conversations),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 28.dp, vertical = 12.dp),
            )
        }
        LazyColumn(Modifier.fillMaxWidth()) {
            for ((group, items) in conversationGroups(list.items)) {
                item(key = group.name) {
                    Text(
                        stringResource(group.label),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 28.dp, end = 28.dp, top = 16.dp, bottom = 4.dp),
                    )
                }
                items(items, key = { it.id }) { item ->
                    ConversationRow(
                        item,
                        selected = item.id == openId,
                        status = list.statuses[item.id],
                        onOpen = { onOpen(item.id) },
                        onRename = { renaming = item },
                        onDelete = { deleting = item },
                    )
                }
            }
        }
    }
}

/** A conversation in the menu, like a drawer item, with a menu on long press. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ConversationRow(
    item: SessionSummary,
    selected: Boolean,
    status: ConversationStatus?,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    // Not while the agent works in it (or waits for a permission answer there).
    val editable = status != ConversationStatus.WORKING && status != ConversationStatus.WAITING
    val colors = MaterialTheme.colorScheme
    Box(Modifier.padding(horizontal = 12.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(56.dp)
                .clip(CircleShape)
                .background(if (selected) colors.secondaryContainer else Color.Transparent)
                .combinedClickable(onClick = onOpen, onLongClick = { menu = true }, onLongClickLabel = stringResource(R.string.chat_conversation_menu))
                .padding(start = 16.dp, end = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                item.title,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (status != null) {
                Spacer(Modifier.width(12.dp))
                StatusMark(status)
            }
        }
        // Anchored at the row's bottom end, so the menu opens below it, on the right.
        Box(Modifier.align(Alignment.BottomEnd)) {
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, shape = RoundedCornerShape(16.dp)) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.chat_rename)) },
                    enabled = editable,
                    onClick = {
                        menu = false
                        onRename()
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.chat_delete)) },
                    enabled = editable,
                    onClick = {
                        menu = false
                        onDelete()
                    },
                )
            }
        }
    }
}

@Composable
private fun RenameDialog(title: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf(TextFieldValue(title, TextRange(0, title.length))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chat_rename_title)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        confirmButton = {
            TextButton(onClick = { onSave(text.text) }, enabled = text.text.isNotBlank()) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

private val DateGroup.label: Int
    get() = when (this) {
        DateGroup.TODAY -> R.string.chat_today
        DateGroup.YESTERDAY -> R.string.chat_yesterday
        DateGroup.PREVIOUS_7_DAYS -> R.string.chat_previous_7_days
        DateGroup.OLDER -> R.string.chat_older
    }

/** A spinner while the agent works; a dot when it waits for permission or finished unseen. */
@Composable
private fun StatusMark(status: ConversationStatus) {
    val description = stringResource(
        when (status) {
            ConversationStatus.WORKING -> R.string.chat_status_working
            ConversationStatus.WAITING -> R.string.chat_status_waiting
            ConversationStatus.UNSEEN -> R.string.chat_status_unseen
        },
    )
    val marked = Modifier.semantics { contentDescription = description }
    if (status == ConversationStatus.WORKING) {
        CircularProgressIndicator(marked.size(14.dp), strokeWidth = 2.dp)
    } else {
        Box(marked.size(8.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
    }
}
