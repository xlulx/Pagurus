package io.github.xlulx.pagurus.ui

import android.text.format.DateUtils
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.xlulx.pagurus.R
import io.github.xlulx.pagurus.agent.ContextUsage
import io.github.xlulx.pagurus.agent.UsageWindow
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/** The account's usage windows as last reported, and when ([updatedAt], ms since the epoch); see [at]. */
data class AccountUsage(val windows: List<UsageWindow>, val updatedAt: Long) {
    /** The fuller window, for the ring: 0 to 1. */
    val fullest: Double get() = windows.mapNotNull { it.utilization }.maxOrNull() ?: 0.0

    /**
     * As it is at [now]: a window whose reset time has passed is empty again, though nothing reported it yet
     * (reports come only with a turn).
     */
    fun at(now: Long): AccountUsage = copy(
        windows = windows.map { window ->
            val resetsAt = window.resetsAtEpochSeconds
            if (resetsAt != null && resetsAt * 1000 <= now) window.copy(utilization = 0.0, resetsAtEpochSeconds = null, status = null) else window
        },
    )

    /** True when a limit is reached. */
    val limited: Boolean get() = windows.any { (it.status != null && it.status != "allowed") || (it.utilization ?: 0.0) >= 1.0 }

    fun toJson(): String = JSONObject()
        .put("updatedAt", updatedAt)
        .put(
            "windows",
            JSONArray(
                windows.map { window ->
                    JSONObject().put("name", window.name).apply {
                        window.utilization?.let { put("utilization", it) }
                        window.resetsAtEpochSeconds?.let { put("resetsAt", it) }
                        window.status?.let { put("status", it) }
                    }
                },
            ),
        ).toString()

    companion object {
        /** Reads what [toJson] wrote; null when it cannot. */
        fun fromJson(text: String?): AccountUsage? = try {
            val json = JSONObject(text ?: return null)
            val windows = json.getJSONArray("windows")
            AccountUsage(
                (0 until windows.length()).map { i ->
                    val window = windows.getJSONObject(i)
                    UsageWindow(
                        name = window.getString("name"),
                        utilization = if (window.has("utilization")) window.getDouble("utilization") else null,
                        resetsAtEpochSeconds = if (window.has("resetsAt")) window.getLong("resetsAt") else null,
                        status = if (window.has("status")) window.getString("status") else null,
                    )
                },
                json.getLong("updatedAt"),
            )
        } catch (e: org.json.JSONException) {
            null
        }
    }
}

/** The header's ring: the fuller usage window; tap for every window and the context. Grey before any report. */
@Composable
fun UsageButton(usage: AccountUsage?, context: ContextUsage?, now: Long = System.currentTimeMillis()) {
    var open by remember { mutableStateOf(false) }
    val description = stringResource(R.string.usage_title)
    val current = usage?.at(now)
    var height by remember { mutableIntStateOf(0) }
    Box(Modifier.onSizeChanged { height = it.height }) {
        IconButton(onClick = { open = true }, modifier = Modifier.semantics { contentDescription = description }) {
            UsageRing(current)
        }
        if (open) {
            HeaderPanel(height, Alignment.TopEnd, onDismiss = { open = false }) {
                UsagePanel(current, context, now)
            }
        }
    }
}

@Composable
private fun UsageRing(usage: AccountUsage?) {
    val track = MaterialTheme.colorScheme.outlineVariant
    val color = when {
        usage == null -> track
        usage.limited -> MaterialTheme.colorScheme.error
        usage.fullest >= WARNING -> warningColor()
        else -> MaterialTheme.colorScheme.primary
    }
    val fraction = usage?.fullest?.toFloat()?.coerceIn(0f, 1f) ?: 0f
    Canvas(Modifier.size(20.dp)) {
        val stroke = 3.dp.toPx()
        val inset = stroke / 2
        val arcSize = Size(size.width - stroke, size.height - stroke)
        drawArc(track, 0f, 360f, useCenter = false, topLeft = Offset(inset, inset), size = arcSize, style = Stroke(stroke))
        if (fraction > 0f) {
            drawArc(color, -90f, 360f * fraction, useCenter = false, topLeft = Offset(inset, inset), size = arcSize, style = Stroke(stroke))
        }
    }
}

@Composable
private fun warningColor(): Color =
    if (MaterialTheme.colorScheme.surface.luminance() > 0.5f) Color(0xFFB86E00) else Color(0xFFFFB74D)

@Composable
private fun UsagePanel(usage: AccountUsage?, context: ContextUsage?, now: Long) {
    Column(Modifier.width(280.dp).padding(horizontal = 20.dp, vertical = 12.dp)) {
        Text(stringResource(R.string.usage_title), style = MaterialTheme.typography.titleSmall)
        if (usage == null || usage.windows.isEmpty()) {
            Text(
                stringResource(R.string.usage_none),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
        } else {
            for (window in usage.windows) {
                Meter(
                    label = windowName(window.name),
                    fraction = window.utilization,
                    caption = window.resetsAtEpochSeconds?.let { stringResource(R.string.usage_resets, resetTime(it * 1000, now)) },
                )
            }
        }
        val window = context?.window
        if (context != null && window != null) {
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Meter(
                label = stringResource(R.string.usage_conversation),
                fraction = context.tokens.toDouble() / window,
                caption = stringResource(R.string.usage_of_context),
            )
        }
    }
}

@Composable
private fun Meter(label: String, fraction: Double?, caption: String?) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row {
            Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            if (fraction != null) Text("${(fraction * 100).roundToInt()}%", style = MaterialTheme.typography.bodyMedium)
        }
        if (fraction != null) {
            LinearProgressIndicator(
                progress = { fraction.toFloat().coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            )
        }
        if (caption != null) {
            Text(caption, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** "5-hour limit", "Weekly limit", "Weekly limit (Opus)", or the name made readable. */
@Composable
internal fun windowName(name: String): String = when (name) {
    "five_hour" -> stringResource(R.string.usage_five_hour)
    "seven_day" -> stringResource(R.string.usage_weekly)
    else -> if (name.startsWith("seven_day_")) {
        stringResource(R.string.usage_weekly_model, name.removePrefix("seven_day_").replaceFirstChar { it.uppercase() })
    } else {
        name.replace('_', ' ').replaceFirstChar { it.uppercase() }
    }
}

/** A reset time: "14:00" within a day, "Mon 09:00" later. */
internal fun resetTime(at: Long, now: Long, locale: Locale = Locale.getDefault()): String {
    val time = DateFormat.getTimeInstance(DateFormat.SHORT, locale).format(Date(at))
    return if (at - now < DateUtils.DAY_IN_MILLIS) time else SimpleDateFormat("EEE", locale).format(Date(at)) + " " + time
}

/** Above this, the ring turns orange. */
private const val WARNING = 0.8
