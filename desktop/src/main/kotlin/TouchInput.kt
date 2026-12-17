package io.github.xlulx.pagurus.desktop

import android.content.SharedPreferences
import android.view.MotionEvent
import kotlin.math.hypot

/** What a finger on the screen is to the desktop. */
enum class TouchMode {
    /** A touch screen: each finger, where it is. */
    DIRECT,

    /** A mouse under the finger: a tap clicks, a long press right-clicks, two fingers scroll. */
    MOUSE,

    /** A laptop's touchpad: a finger moves the pointer, a tap clicks, two fingers scroll or, tapped, right-click. */
    TOUCHPAD,
}

/** Where touch input goes: the compositor, or a test's record. */
interface TouchSeat {
    fun motion(x: Float, y: Float)

    fun button(button: Int, pressed: Boolean)

    /** Fingers scrolling, in screen pixels, positive down and right; [stop] once they are lifted. */
    fun scroll(dx: Float, dy: Float, stop: Boolean)

    fun touch(action: Int, id: Int, x: Float, y: Float)

    companion object {
        const val TOUCH_DOWN = 0
        const val TOUCH_MOTION = 1
        const val TOUCH_UP = 2
        const val TOUCH_CANCEL = 3
    }
}

/** Runs a block later, on the thread touch comes on; the returned block cancels it. */
fun interface TouchTimer {
    fun after(millis: Long, block: () -> Unit): () -> Unit
}

/** The touch mode each shell had last, kept by the app. The mobile shell starts direct, the desktop one as a mouse. */
class TouchModes(private val prefs: SharedPreferences) {
    fun get(mobileShell: Boolean): TouchMode {
        val default = if (mobileShell) TouchMode.DIRECT else TouchMode.MOUSE
        val kept = prefs.getString(key(mobileShell), null) ?: return default
        return TouchMode.entries.firstOrNull { it.name == kept } ?: default
    }

    fun set(mobileShell: Boolean, mode: TouchMode) {
        prefs.edit().putString(key(mobileShell), mode.name).apply()
    }

    private fun key(mobileShell: Boolean) = if (mobileShell) "touch_mobile" else "touch_desktop"
}

/**
 * A finger's events, in the screen's pixels, as the desktop's [mode] makes them: touch, or a pointer with its buttons
 * and scrolling. [slop] is how far a finger moves before it counts as moving.
 */
class TouchInput(
    private val seat: TouchSeat,
    private val timer: TouchTimer,
    private val slop: Float,
    private val longPressMillis: Long = LONG_PRESS_MILLIS,
) {
    var mode = TouchMode.MOUSE
        set(value) {
            if (value == field) return
            cancel()
            field = value
        }

    private var width = 0f
    private var height = 0f

    /** The touchpad's pointer; the middle of the screen at first. */
    private var pointerX = Float.NaN
    private var pointerY = 0f

    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var lastX = 0f
    private var lastY = 0f
    private var fingers = 0
    private var moved = false
    private var pressed = false
    private var scrolling = false
    private var scrolled = false
    private var ignored = false

    /** Where two fingers were; NaN after a finger came or went. */
    private var centerX = Float.NaN
    private var centerY = Float.NaN

    /** How far they went before scrolling. */
    private var travel = 0f

    private var cancelLongPress: (() -> Unit)? = null

    /** When the touchpad was last tapped: a touch soon after holds the button. */
    private var tappedAt: Long? = null

    /** The screen's size, which the touchpad's pointer stays in. */
    fun size(width: Int, height: Int) {
        this.width = width.toFloat()
        this.height = height.toFloat()
        if (!pointerX.isNaN()) placePointer(pointerX, pointerY)
    }

    fun onTouch(event: MotionEvent) {
        if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
            cancel()
            return
        }
        when (mode) {
            TouchMode.DIRECT -> direct(event)
            TouchMode.MOUSE -> mouse(event)
            TouchMode.TOUCHPAD -> touchpad(event)
        }
    }

    /** What the fingers held is let go, and the rest of their touch is ignored. */
    fun cancel() {
        stopLongPress()
        when (mode) {
            TouchMode.DIRECT -> if (fingers > 0) seat.touch(TouchSeat.TOUCH_CANCEL, 0, 0f, 0f)
            TouchMode.MOUSE, TouchMode.TOUCHPAD -> {
                if (pressed) seat.button(DesktopInput.BTN_LEFT, false)
                if (scrolled) seat.scroll(0f, 0f, true)
            }
        }
        pressed = false
        scrolling = false
        scrolled = false
        fingers = 0
        ignored = true
    }

    private fun direct(event: MotionEvent) {
        val index = event.actionIndex
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                ignored = false
                fingers = 1
                seat.touch(TouchSeat.TOUCH_DOWN, event.getPointerId(0), event.getX(0), event.getY(0))
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (!ignored) {
                fingers++
                seat.touch(TouchSeat.TOUCH_DOWN, event.getPointerId(index), event.getX(index), event.getY(index))
            }
            MotionEvent.ACTION_MOVE -> if (!ignored) {
                for (i in 0 until event.pointerCount) {
                    seat.touch(TouchSeat.TOUCH_MOTION, event.getPointerId(i), event.getX(i), event.getY(i))
                }
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> if (!ignored) {
                fingers--
                seat.touch(TouchSeat.TOUCH_UP, event.getPointerId(index), event.getX(index), event.getY(index))
            }
        }
    }

    private fun mouse(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                begin(event)
                seat.motion(downX, downY)
                cancelLongPress = timer.after(longPressMillis) {
                    cancelLongPress = null
                    if (!moved && !scrolling) {
                        click(DesktopInput.BTN_RIGHT)
                        ignored = true
                    }
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (!ignored) twoFingers(event)
            MotionEvent.ACTION_POINTER_UP -> centerX = Float.NaN
            MotionEvent.ACTION_MOVE -> if (!ignored) {
                if (scrolling) {
                    scroll(event)
                } else if (moved || far(event.x, event.y)) {
                    if (!moved) {
                        moved = true
                        stopLongPress()
                        seat.button(DesktopInput.BTN_LEFT, true)
                        pressed = true
                    }
                    seat.motion(event.x, event.y)
                }
            }
            MotionEvent.ACTION_UP -> {
                stopLongPress()
                if (!ignored) {
                    when {
                        scrolling -> if (scrolled) seat.scroll(0f, 0f, true)
                        pressed -> {
                            seat.motion(event.x, event.y)
                            seat.button(DesktopInput.BTN_LEFT, false)
                        }
                        else -> click(DesktopInput.BTN_LEFT)
                    }
                }
                end()
            }
        }
    }

    private fun touchpad(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                begin(event)
                lastX = downX
                lastY = downY
                if (pointerX.isNaN()) placePointer(width / 2, height / 2)
                if (tappedAt?.let { event.eventTime - it <= DOUBLE_TAP_MILLIS } == true) {
                    seat.button(DesktopInput.BTN_LEFT, true)
                    pressed = true
                }
                tappedAt = null
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (!ignored) {
                fingers = maxOf(fingers, event.pointerCount)
                if (!pressed) twoFingers(event)
            }
            MotionEvent.ACTION_POINTER_UP -> centerX = Float.NaN
            MotionEvent.ACTION_MOVE -> if (!ignored) {
                if (scrolling) {
                    scroll(event)
                } else if (event.pointerCount == 1 && (moved || far(event.x, event.y))) {
                    moved = true
                    placePointer(pointerX + (event.x - lastX) * POINTER_SPEED, pointerY + (event.y - lastY) * POINTER_SPEED)
                    lastX = event.x
                    lastY = event.y
                    seat.motion(pointerX, pointerY)
                }
            }
            MotionEvent.ACTION_UP -> {
                if (!ignored) {
                    val tap = event.eventTime - downTime <= TAP_MILLIS
                    when {
                        scrolling -> if (scrolled) {
                            seat.scroll(0f, 0f, true)
                        } else if (tap && fingers == 2) {
                            click(DesktopInput.BTN_RIGHT)
                        }
                        pressed -> seat.button(DesktopInput.BTN_LEFT, false)
                        !moved && tap -> {
                            click(DesktopInput.BTN_LEFT)
                            tappedAt = event.eventTime
                        }
                    }
                }
                end()
            }
        }
    }

    private fun begin(event: MotionEvent) {
        stopLongPress()
        downX = event.x
        downY = event.y
        downTime = event.eventTime
        fingers = 1
        moved = false
        pressed = false
        scrolling = false
        scrolled = false
        ignored = false
        centerX = Float.NaN
    }

    private fun end() {
        pressed = false
        scrolling = false
        scrolled = false
        fingers = 0
    }

    /** A second finger: what the first held is let go, and the two scroll. */
    private fun twoFingers(event: MotionEvent) {
        stopLongPress()
        if (pressed) {
            seat.button(DesktopInput.BTN_LEFT, false)
            pressed = false
        }
        scrolling = true
        centerX = Float.NaN
        travel = 0f
        fingers = maxOf(fingers, event.pointerCount)
    }

    /** The content follows the fingers, as on Android. */
    private fun scroll(event: MotionEvent) {
        if (event.pointerCount < 2) return
        val x = (event.getX(0) + event.getX(1)) / 2
        val y = (event.getY(0) + event.getY(1)) / 2
        if (!centerX.isNaN()) {
            val dx = x - centerX
            val dy = y - centerY
            travel += hypot(dx, dy)
            if (scrolled || travel > slop) {
                seat.scroll(-dx, -dy, false)
                scrolled = true
            }
        }
        centerX = x
        centerY = y
    }

    private fun far(x: Float, y: Float) = hypot(x - downX, y - downY) > slop

    private fun click(button: Int) {
        seat.button(button, true)
        seat.button(button, false)
    }

    private fun placePointer(x: Float, y: Float) {
        pointerX = x.coerceIn(0f, maxOf(width - 1, 0f))
        pointerY = y.coerceIn(0f, maxOf(height - 1, 0f))
    }

    private fun stopLongPress() {
        cancelLongPress?.invoke()
        cancelLongPress = null
    }

    companion object {
        const val LONG_PRESS_MILLIS = 500L
        const val TAP_MILLIS = 250L
        const val DOUBLE_TAP_MILLIS = 300L

        /** The touchpad's pointer moves this much further than the finger. */
        const val POINTER_SPEED = 1.5f
    }
}
