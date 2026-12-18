package io.github.xlulx.pagurus.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.coerceAtMost
import androidx.compose.ui.unit.dp

/** The places, as a strip across the bottom; [atTop], a small one at the top's middle, for tablets. */
@Composable
fun BottomBar(segments: List<Segment>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier, atTop: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val outer = RoundedCornerShape(BOTTOM_BAR_HEIGHT / 2)
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .windowInsetsPadding(if (atTop) WindowInsets.statusBars else WindowInsets.navigationBars)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        val most = if (atTop) TOP_ITEM_WIDTH * segments.size.coerceAtMost(MAX_VISIBLE) + STRIP_PADDING * 2 else 560.dp
        val width = maxWidth.coerceAtMost(most)
        val item = (width - STRIP_PADDING * 2) / segments.size.coerceAtMost(MAX_VISIBLE)
        Row(
            Modifier
                .width(width)
                .height(BOTTOM_BAR_HEIGHT)
                .clip(outer)
                .background(colors.surfaceContainer)
                .border(1.dp, colors.outlineVariant, outer)
                .horizontalScroll(rememberScrollState())
                .padding(STRIP_PADDING)
                .selectableGroup(),
        ) {
            segments.forEachIndexed { i, segment ->
                val on = i == selected
                val content = if (on) colors.onSecondaryContainer else colors.onSurfaceVariant
                Column(
                    Modifier
                        .width(item)
                        .height(BOTTOM_BAR_HEIGHT - STRIP_PADDING * 2)
                        .clip(RoundedCornerShape(BOTTOM_BAR_HEIGHT / 2))
                        .background(if (on) colors.secondaryContainer else Color.Transparent)
                        .selectable(selected = on, role = Role.Tab, onClick = { onSelect(i) }),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                ) {
                    segment.icon?.let { Icon(painterResource(it), contentDescription = null, tint = content, modifier = Modifier.size(24.dp)) }
                    Text(
                        segment.label,
                        color = content,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (on) FontWeight.Bold else FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

internal val BOTTOM_BAR_HEIGHT = 64.dp
private val STRIP_PADDING = 4.dp
private val TOP_ITEM_WIDTH = 104.dp
private const val MAX_VISIBLE = 5
