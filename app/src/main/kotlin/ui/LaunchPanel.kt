package io.github.xlulx.pagurus.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.xlulx.pagurus.R

class LaunchButton(val label: String, @param:DrawableRes val icon: Int, val onClick: () -> Unit, val enabled: Boolean = true)

/** In place of the button while something installs: filled as far as it has come. */
class LaunchProgress(val label: String, val percent: Int, @param:DrawableRes val icon: Int)

class LaunchStop(val label: String, val onClick: () -> Unit, val enabled: Boolean = true)

/** A page that is mostly one action: [above] at the top, the action at the bottom, where the thumb is. */
@Composable
fun LaunchPage(
    modifier: Modifier = Modifier,
    above: (@Composable (Modifier) -> Unit)? = null,
    launch: @Composable (Modifier) -> Unit,
) {
    val width = Modifier.widthIn(max = 720.dp).fillMaxWidth()
    BoxWithConstraints(modifier.fillMaxSize()) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).heightIn(min = maxHeight).padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(32.dp, Alignment.Bottom),
        ) {
            if (above != null) {
                above(width)
                Spacer(Modifier.weight(1f))
            }
            launch(width)
        }
    }
}

/** A title, what [content] says about where things stand, and the big button with its stop button beside it. */
@Composable
fun LaunchPanel(
    title: String,
    button: LaunchButton?,
    modifier: Modifier = Modifier,
    progress: LaunchProgress? = null,
    stop: LaunchStop? = null,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    val size = if (LocalTablet.current) LaunchSize.TABLET else LaunchSize.PHONE
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
        content()
        if (button == null && progress == null && stop == null) return@Column
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            val shape = RoundedCornerShape(size.corner)
            val launchWidth = size.width?.let { Modifier.width(it) } ?: Modifier.weight(1f)
            if (progress != null) {
                ProgressBox(progress, size, launchWidth.height(size.height))
            } else if (button != null) {
                Button(
                    onClick = button.onClick,
                    enabled = button.enabled,
                    modifier = launchWidth.height(size.height),
                    shape = shape,
                ) {
                    LaunchLabel(button.label, button.icon, size)
                }
            }
            if (stop != null) {
                OutlinedIconButton(
                    onClick = stop.onClick,
                    enabled = stop.enabled,
                    modifier = Modifier.size(size.height),
                    shape = shape,
                ) {
                    Icon(painterResource(R.drawable.ic_stop), contentDescription = stop.label)
                }
            }
        }
    }
}

@Composable
private fun ProgressBox(progress: LaunchProgress, size: LaunchSize, modifier: Modifier) {
    val fraction by animateFloatAsState(progress.percent / 100f, label = "progress")
    Box(
        modifier.clip(RoundedCornerShape(size.corner)).background(MaterialTheme.colorScheme.surfaceVariant)
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(progress.percent / 100f, 0f..1f) },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.align(Alignment.CenterStart).fillMaxHeight().fillMaxWidth(fraction)
                .background(MaterialTheme.colorScheme.primaryContainer),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            LaunchLabel(progress.label, progress.icon, size, MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
private fun RowScope.LaunchLabel(
    label: String,
    @DrawableRes icon: Int,
    size: LaunchSize,
    color: Color = LocalContentColor.current,
) {
    Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(size.icon), tint = color)
    Spacer(Modifier.size(size.gap))
    Text(label, style = size.text(), color = color, maxLines = 1)
}

/** On a phone the button takes the width, for the thumb; on a tablet that would be a bar across the screen. */
private enum class LaunchSize(val height: Dp, val width: Dp?, val corner: Dp, val icon: Dp, val gap: Dp) {
    PHONE(64.dp, null, 20.dp, 28.dp, 12.dp),
    TABLET(56.dp, 256.dp, 18.dp, 24.dp, 10.dp),
    ;

    @Composable
    fun text(): TextStyle = if (this == PHONE) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium
}
