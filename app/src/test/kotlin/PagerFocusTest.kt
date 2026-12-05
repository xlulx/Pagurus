package io.github.xlulx.pagurus

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import io.github.xlulx.pagurus.ui.ReleaseFocusOnPageChange
import io.github.xlulx.pagurus.ui.pagerPageFocus
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PagerFocusTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `a page left behind loses focus and can't take it back`() {
        var focused = false
        compose.setContent {
            val pager = rememberPagerState { 2 }
            ReleaseFocusOnPageChange(pager)
            HorizontalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 1) { page ->
                val track = Modifier.onFocusChanged { if (page == 0) focused = it.hasFocus }
                BasicTextField(
                    "",
                    {},
                    Modifier.pagerPageFocus(pager, page).fillMaxSize().testTag("field $page").then(track),
                )
            }
        }
        compose.onNodeWithTag("field 0").performClick()
        assertTrue(focused)

        compose.onRoot().performTouchInput { swipeLeft() }
        compose.waitForIdle()

        assertFalse(focused)
    }
}
