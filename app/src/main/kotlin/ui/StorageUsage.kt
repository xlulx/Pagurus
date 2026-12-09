package io.github.xlulx.pagurus.ui

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.xlulx.pagurus.R
import io.github.xlulx.pagurus.runtime.DiskUsage

/** One part of the device's storage: its colour in the bar and its line below it. */
private class StoragePart(val label: Int, val bytes: Long, val color: Color)

/**
 * The device's storage as one bar, Linux's parts first, and a line per part. Fixed colours, checked for colour
 * blindness against the card in both themes; the lines name every part, so colour is never the only key.
 */
@Composable
fun StorageUsage(usage: DiskUsage?, enabled: Boolean, onCleanUp: () -> Unit) {
    val style = MaterialTheme.typography.bodySmall
    if (usage == null) {
        Text(stringResource(R.string.env_disk_measuring), style = style)
        return
    }
    val context = LocalContext.current
    val size = { bytes: Long -> Formatter.formatShortFileSize(context, bytes) }
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val parts = listOf(
        StoragePart(R.string.env_disk_system, usage.system, if (dark) Color(0xFF338CED) else Color(0xFF257DE0)),
        StoragePart(R.string.env_disk_home, usage.home, if (dark) Color(0xFFE76624) else Color(0xFFF47230)),
        StoragePart(R.string.env_disk_leftovers, usage.leftovers, if (dark) Color(0xFF00A888) else Color(0xFF00B894)),
        StoragePart(R.string.env_disk_other, usage.other, MaterialTheme.colorScheme.outline),
        StoragePart(R.string.env_disk_free, usage.free, MaterialTheme.colorScheme.outlineVariant),
    )
    val lines = parts.map { stringResource(it.label, size(it.bytes)) }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (usage.total > 0) {
            Row(
                Modifier.padding(bottom = 6.dp).fillMaxWidth().height(8.dp).clip(CircleShape)
                    .semantics { contentDescription = lines.joinToString(", ") },
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                for (part in parts.filter { it.bytes > 0 }) {
                    Box(Modifier.weight(part.bytes.toFloat()).height(8.dp).background(part.color))
                }
            }
        }
        for ((part, line) in parts.zip(lines)) {
            if (part.label == R.string.env_disk_leftovers && part.bytes == 0L) continue
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(part.color))
                Text(line, style = style, modifier = Modifier.padding(start = 8.dp))
            }
        }
        if (usage.leftovers > 0) {
            TextButton(onClick = onCleanUp, enabled = enabled) { Text(stringResource(R.string.env_clean_up)) }
        }
    }
}
