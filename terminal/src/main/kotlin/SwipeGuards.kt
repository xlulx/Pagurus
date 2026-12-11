package io.github.xlulx.pagurus.terminal

import android.view.MotionEvent
import android.view.View
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Velocity
import kotlin.math.abs

internal class KeepVerticalDrags(private val touchSlop: Int) : View.OnTouchListener {
    private var downX = 0f
    private var downY = 0f

    override fun onTouch(view: View, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
            }
            MotionEvent.ACTION_POINTER_DOWN -> view.parent?.requestDisallowInterceptTouchEvent(true)
            MotionEvent.ACTION_MOVE -> {
                val dy = abs(event.y - downY)
                if (dy > touchSlop && dy > abs(event.x - downX)) view.parent?.requestDisallowInterceptTouchEvent(true)
            }
        }
        return false
    }
}

private object KeepHorizontalScroll : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) = available.copy(y = 0f)

    override suspend fun onPostFling(consumed: Velocity, available: Velocity) = available.copy(y = 0f)
}

/** Must come before the horizontal scroll. */
internal fun Modifier.keepHorizontalScroll(): Modifier = nestedScroll(KeepHorizontalScroll)
