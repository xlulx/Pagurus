package io.github.xlulx.pagurus.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
 * date, the open one highlighted, each with its status.
 */
@Composable
fun ConversationDrawer(
    list: ConversationList,
    openId: String?,
    onNewChat: () -> Unit,
    onOpen: (String) -> Unit,
) {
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
                    NavigationDrawerItem(
                        label = { Text(item.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        selected = item.id == openId,
                        onClick = { onOpen(item.id) },
                        badge = { list.statuses[item.id]?.let { StatusMark(it) } },
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                }
            }
        }
    }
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
