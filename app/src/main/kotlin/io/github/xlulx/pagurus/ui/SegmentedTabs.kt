package io.github.xlulx.pagurus.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.unit.dp

/** One segment of [SegmentedTabs]: its [label] and, optionally, an [icon] drawable. */
data class Segment(val label: String, val icon: Int? = null)

/** Tabs as one rounded strip, the selected one filled; [fill] spreads them over the width. */
@Composable
fun SegmentedTabs(
    segments: List<Segment>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    fill: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val outer = RoundedCornerShape(22.dp)
    val inner = RoundedCornerShape(18.dp)
    Row(
        modifier
            .clip(outer)
            .background(colors.surfaceContainerHigh)
            .border(1.dp, colors.outlineVariant, outer)
            .padding(3.dp)
            .selectableGroup(),
    ) {
        segments.forEachIndexed { i, segment ->
            val on = i == selected
            val content = if (on) colors.onPrimary else colors.onSurfaceVariant
            Row(
                (if (fill) Modifier.weight(1f) else Modifier)
                    .height(38.dp)
                    .clip(inner)
                    .background(if (on) colors.primary else Color.Transparent)
                    .selectable(selected = on, role = Role.Tab, onClick = { onSelect(i) })
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            ) {
                segment.icon?.let { Icon(painterResource(it), contentDescription = null, tint = content, modifier = Modifier.size(18.dp)) }
                Text(
                    segment.label,
                    color = content,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }
    }
}
