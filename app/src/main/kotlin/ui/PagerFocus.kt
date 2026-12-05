package io.github.xlulx.pagurus.ui

import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import kotlinx.coroutines.flow.drop

/** Drops focus and closes the keyboard when [pager] leaves a page, so typing can't go on in a page off screen. */
@Composable
fun ReleaseFocusOnPageChange(pager: PagerState) {
    val focus = LocalFocusManager.current
    val view = LocalView.current
    LaunchedEffect(pager) {
        snapshotFlow { pager.currentPage }.drop(1).collect {
            // The terminal is a classic View with its own input connection; Compose's focus doesn't reach it.
            view.findFocus()?.takeIf { it !== view }?.clearFocus()
            focus.clearFocus(force = true)
            view.context.getSystemService(InputMethodManager::class.java)
                ?.hideSoftInputFromWindow(view.windowToken, 0)
        }
    }
}

/** Keeps focus out of [page] while it isn't [pager]'s current page; pages off screen stay composed. */
fun Modifier.pagerPageFocus(pager: PagerState, page: Int): Modifier = this
    .focusProperties { onEnter = { if (page != pager.currentPage) cancelFocusChange() } }
    .focusGroup()
