package io.github.xlulx.pagurus.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties

/** The look of the header's panels and of the ⋮ menu: soft corners, a thin outline, a light shadow. */
@Composable
fun PanelSurface(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        modifier,
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 3.dp,
        content = content,
    )
}

/**
 * A panel that grows down from below its anchor, the layout it is placed in ([anchorHeight] high), aligned with
 * its start or end ([alignment]). It scrolls when taller than the screen allows; a tap outside or back closes it.
 */
@Composable
fun HeaderPanel(
    anchorHeight: Int,
    alignment: Alignment,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val density = LocalDensity.current
    val gap = with(density) { PANEL_GAP.roundToPx() }
    val maxHeight = with(density) { (LocalWindowInfo.current.containerSize.height * MAX_SCREEN_FRACTION).toDp() }
    Popup(
        alignment = alignment,
        offset = IntOffset(0, anchorHeight + gap),
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true),
    ) {
        val shown = remember { MutableTransitionState(false) }.apply { targetState = true }
        AnimatedVisibility(shown, enter = expandVertically(expandFrom = Alignment.Top) + fadeIn()) {
            PanelSurface(modifier) {
                Column(Modifier.heightIn(max = maxHeight).verticalScroll(rememberScrollState()), content = content)
            }
        }
    }
}

private val PANEL_GAP = 4.dp

/** The panel stops this far down the screen and scrolls instead. */
private const val MAX_SCREEN_FRACTION = 0.75f
