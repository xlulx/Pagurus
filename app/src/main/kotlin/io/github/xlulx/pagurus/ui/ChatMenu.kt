package io.github.xlulx.pagurus.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import io.github.xlulx.pagurus.R

/**
 * The header's ⋮: opens a column that grows down from it with New chat above Conversations. Tapping ⋮ again,
 * outside, or back closes it.
 */
@Composable
fun ChatMenu(newChatEnabled: Boolean, onNewChat: () -> Unit, onConversations: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    val description = stringResource(R.string.chat_menu)
    Box {
        IconButton(onClick = { open = true }) {
            Icon(painterResource(R.drawable.ic_more_vert), contentDescription = description)
        }
        if (open) {
            // The column's top padding is pulled back, so its ⋮ lies exactly over the header's.
            val inset = with(LocalDensity.current) { MENU_PADDING.roundToPx() }
            Popup(
                offset = IntOffset(0, -inset),
                onDismissRequest = { open = false },
                properties = PopupProperties(focusable = true),
            ) {
                val shown = remember { MutableTransitionState(false) }.apply { targetState = true }
                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    shadowElevation = 3.dp,
                ) {
                    Column(Modifier.padding(vertical = MENU_PADDING), horizontalAlignment = Alignment.CenterHorizontally) {
                        FilledTonalIconButton(onClick = { open = false }) {
                            Icon(painterResource(R.drawable.ic_more_vert), contentDescription = description)
                        }
                        AnimatedVisibility(shown, enter = expandVertically(expandFrom = Alignment.Top) + fadeIn()) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                IconButton(
                                    onClick = {
                                        open = false
                                        onNewChat()
                                    },
                                    enabled = newChatEnabled,
                                ) {
                                    Icon(painterResource(R.drawable.ic_edit_square), contentDescription = stringResource(R.string.chat_new))
                                }
                                IconButton(onClick = {
                                    open = false
                                    onConversations()
                                }) {
                                    Icon(painterResource(R.drawable.ic_history), contentDescription = stringResource(R.string.chat_conversations))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private val MENU_PADDING = 4.dp
