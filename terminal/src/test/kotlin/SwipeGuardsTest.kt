package io.github.xlulx.pagurus.terminal

import android.view.View
import android.view.ViewConfiguration
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SwipeGuardsTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var pager: PagerState

    private fun pages(first: @Composable () -> Unit) = compose.setContent {
        pager = rememberPagerState { 2 }
        HorizontalPager(pager, Modifier.fillMaxSize()) { page -> if (page == 0) first() else Box(Modifier.fillMaxSize()) }
    }

    private fun view(guarded: Boolean) = pages {
        AndroidView(
            factory = { ctx ->
                // Like the terminal, the view takes the touches it gets.
                View(ctx).apply {
                    isClickable = true
                    if (guarded) setOnTouchListener(KeepVerticalDrags(ViewConfiguration.get(ctx).scaledTouchSlop))
                }
            },
            modifier = Modifier.fillMaxSize().testTag("view"),
        )
    }

    private fun dragDownThenSideways() = compose.onNodeWithTag("view").performTouchInput {
        down(center)
        repeat(10) { moveBy(Offset(0f, 20f)) }
        repeat(20) { moveBy(Offset(-40f, 0f)) }
        up()
    }

    @Test
    fun `a vertical drag that drifts sideways keeps the page`() {
        view(guarded = true)
        dragDownThenSideways()
        compose.waitForIdle()
        assertEquals(0, pager.currentPage)
    }

    @Test
    fun `without the guard the same drag changes the page`() {
        view(guarded = false)
        dragDownThenSideways()
        compose.waitForIdle()
        assertEquals(1, pager.currentPage)
    }

    @Test
    fun `a sideways swipe on the view still changes the page`() {
        view(guarded = true)
        compose.onNodeWithTag("view").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertEquals(1, pager.currentPage)
    }

    private fun tabs(guarded: Boolean) = pages {
        val keep = if (guarded) Modifier.keepHorizontalScroll() else Modifier
        Row(Modifier.fillMaxWidth().height(48.dp).testTag("tabs").then(keep).horizontalScroll(rememberScrollState())) {
            repeat(10) { Box(Modifier.width(120.dp).height(48.dp)) }
        }
    }

    private fun swipeTabsPastTheEnd() = compose.onNodeWithTag("tabs").performTouchInput {
        repeat(3) { swipeLeft() }
    }

    @Test
    fun `scrolling the tabs past their end keeps the page`() {
        tabs(guarded = true)
        swipeTabsPastTheEnd()
        compose.waitForIdle()
        assertEquals(0, pager.currentPage)
    }

    @Test
    fun `without the guard scrolling the tabs past their end changes the page`() {
        tabs(guarded = false)
        swipeTabsPastTheEnd()
        compose.waitForIdle()
        assertEquals(1, pager.currentPage)
    }
}
