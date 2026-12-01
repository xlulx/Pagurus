package io.github.xlulx.pagurus.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.xlulx.pagurus.R
import io.github.xlulx.pagurus.agent.AgentTask
import io.github.xlulx.pagurus.agent.TaskStatus

/**
 * The agent's task list, pinned above the message box: one line with how many tasks are done and what is being
 * done now; tapping it opens the list.
 */
@Composable
fun TaskStrip(tasks: List<AgentTask>, modifier: Modifier = Modifier) {
    var open by rememberSaveable { mutableStateOf(false) }
    val done = tasks.count { it.status == TaskStatus.COMPLETED }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 4.dp).animateContentSize(),
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(painterResource(R.drawable.ic_checklist), contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    taskSummary(tasks, done, open),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    painterResource(if (open) R.drawable.ic_keyboard_arrow_down else R.drawable.ic_keyboard_arrow_up),
                    contentDescription = stringResource(if (open) R.string.chat_tasks_hide else R.string.chat_tasks_show),
                )
            }
            if (open) {
                Column(Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, bottom = 8.dp)) {
                    for (task in tasks) TaskRow(task)
                }
            }
        }
    }
}

/** "2/5 · Running tests" closed, "Tasks 2/5" open. */
@Composable
private fun taskSummary(tasks: List<AgentTask>, done: Int, open: Boolean): String {
    val count = "$done/${tasks.size}"
    if (open) return stringResource(R.string.chat_tasks) + "  " + count
    val current = tasks.firstOrNull { it.status == TaskStatus.IN_PROGRESS }
    return if (current == null) count else "$count · ${current.activeForm ?: current.subject}"
}

@Composable
private fun TaskRow(task: AgentTask) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            painterResource(
                when (task.status) {
                    TaskStatus.COMPLETED -> R.drawable.ic_check_box
                    TaskStatus.IN_PROGRESS -> R.drawable.ic_contrast
                    TaskStatus.PENDING -> R.drawable.ic_check_box_outline_blank
                },
            ),
            contentDescription = stringResource(
                when (task.status) {
                    TaskStatus.COMPLETED -> R.string.chat_task_done
                    TaskStatus.IN_PROGRESS -> R.string.chat_task_in_progress
                    TaskStatus.PENDING -> R.string.chat_task_pending
                },
            ),
            tint = if (task.status == TaskStatus.IN_PROGRESS) colors.primary else colors.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(8.dp))
        when (task.status) {
            TaskStatus.COMPLETED -> Text(
                task.subject,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                textDecoration = TextDecoration.LineThrough,
            )
            TaskStatus.IN_PROGRESS -> Text(
                task.activeForm ?: task.subject,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            TaskStatus.PENDING -> Text(task.subject, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
