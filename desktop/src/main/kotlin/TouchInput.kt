package io.github.xlulx.pagurus.desktop

import android.content.SharedPreferences
import android.view.MotionEvent
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln

/** What a finger on the screen is to the desktop. */
enum class TouchMode {
    /** A touch screen: each finger, where it is. */
    DIRECT,

    /**
     * A laptop's touchpad: a finger moves the pointer, a tap clicks, a long press holds the button to drag; two
     * fingers scroll, zoom by pinching or, tapped, right-click.
     */
    TOUCHPAD,
}

/** Where touch input goes: the compositor, or a test's record. */
interface TouchSeat {
    fun motion(x: Float, y: Float)

    fun button(button: Int, pressed: Boolean)

    /** Fingers scrolling, in screen pixels, positive down and right; [stop] once they are lifted. */
    fun scroll(dx: Float, dy: Float, stop: Boolean)

    /** Wheel steps, in 1/120 of one, positive down. */
    fun wheel(vertical120: Int)

    fun key(evdevCode: Int, pressed: Boolean)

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

/** A key [send] holds down while any of its holders (0 to 7) does. */
class SharedKey(private val code: Int, private val send: (Int, Boolean) -> Unit) {
    private var holders = 0

    fun press(holder: Int, pressed: Boolean) {
        val before = holders != 0
        holders = if (pressed) holders or (1 shl holder) else holders and (1 shl holder).inv()
        val after = holders != 0
        if (before != after) send(code, after)
    }
}

/** The touch mode each shell had last, kept by the app. The mobile shell starts direct, the desktop one as a touchpad. */
class TouchModes(private val prefs: SharedPreferences) {
    fun get(mobileShell: Boolean): TouchMode {
        val default = if (mobileShell) TouchMode.DIRECT else TouchMode.TOUCHPAD
        val kept = prefs.getString(key(mobileShell), null) ?: return default
        return TouchMode.entries.firstOrNull { it.name == kept } ?: default
    }

    fun set(mobileShell: Boolean, mode: TouchMode) {
        prefs.edit().putString(key(mobileShell), mode.name).apply()
    }

    private fun key(mobileShell: Boolean) = if (mobileShell) "touch_mobile" else "touch_desktop"
}

/** Where the touchpad's pointer is, in the screen's pixels; x is NaN until it has been placed. */
class TouchPointer {
    var x = Float.NaN
    var y = 0f
}

/**
 * A finger's events, in the screen's pixels, as the desktop's [mode] makes them: touch, or a touchpad's pointer,
 * buttons, scrolling and zoom. [slop] is how far a finger moves before it counts as moving; [held] is told when a long
 * press holds the button. A [pointer] kept elsewhere outlives this.
 */
class TouchInput(
    private val seat: TouchSeat,
    private val timer: TouchTimer,
    private val slop: Float,
    private val pointer: TouchPointer = TouchPointer(),
    private val held: () -> Unit = {},
) {
    var mode = TouchMode.TOUCHPAD
        set(value) {
            if (value == field) return
            cancel()
            field = value
        }

    private var width = 0f
    private var height = 0f

    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var lastX = 0f
    private var lastY = 0f
    private var fingers = 0
    private var moved = false
    private var pressed = false
    private var ignored = false
    private var cancelHold: (() -> Unit)? = null

    private var twoFingers = TwoFingers.NONE

    /** Where two fingers were; NaN after a finger came or went. */
    private var centerX = Float.NaN
    private var centerY = Float.NaN
    private var travel = 0f
    private var startSpread = 0f

    /** The zoom's wheel steps so far, as the log of the fingers' spread. */
    private var zoomed = 0f

    /** The scroll's speed in pixels a millisecond, for a fling, and when the fingers were last where they were. */
    private var speedX = 0f
    private var speedY = 0f
    private var sampled = false
    private var sampledAt = 0L

    /** Where the finger left after a two-finger tap was; moving it away makes no tap. */
    private var restX = 0f
    private var restY = 0f
    private var cancelFling: (() -> Unit)? = null

    /** The screen's size, which the touchpad's pointer stays in. */
    fun size(width: Int, height: Int) {
        this.width = width.toFloat()
        this.height = height.toFloat()
        if (!pointer.x.isNaN()) placePointer(pointer.x, pointer.y)
    }

    fun onTouch(event: MotionEvent) {
        if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
            cancel()
            return
        }
        when (mode) {
            TouchMode.DIRECT -> direct(event)
            TouchMode.TOUCHPAD -> touchpad(event)
        }
    }

    /** What the fingers held is let go, and the rest of their touch is ignored. */
    fun cancel() {
        stopHold()
        stopFling()
        when (mode) {
            TouchMode.DIRECT -> if (fingers > 0) seat.touch(TouchSeat.TOUCH_CANCEL, 0, 0f, 0f)
            TouchMode.TOUCHPAD -> {
                if (pressed) seat.button(DesktopInput.BTN_LEFT, false)
                endTwoFingers()
            }
        }
        pressed = false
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

    private fun touchpad(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stopHold()
                stopFling()
                downX = event.x
                downY = event.y
                lastX = downX
                lastY = downY
                downTime = event.eventTime
                fingers = 1
                moved = false
                pressed = false
                ignored = false
                twoFingers = TwoFingers.NONE
                if (pointer.x.isNaN()) placePointer(width / 2, height / 2)
                seat.motion(pointer.x, pointer.y)
                cancelHold = timer.after(HOLD_MILLIS) {
                    cancelHold = null
                    if (!moved && fingers == 1) {
                        seat.button(DesktopInput.BTN_LEFT, true)
                        pressed = true
                        held()
                    }
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (!ignored) {
                stopHold()
                fingers = maxOf(fingers, event.pointerCount)
                if (pressed) {
                    seat.button(DesktopInput.BTN_LEFT, false)
                    pressed = false
                }
                val fresh = twoFingers == TwoFingers.NONE
                if (fresh) twoFingers = TwoFingers.UNDECIDED
                baseline(event, fresh)
            }
            MotionEvent.ACTION_POINTER_UP -> if (!ignored) {
                // A fling goes on from the scroll; the finger left behind moves nothing.
                if (twoFingers == TwoFingers.UNDECIDED) {
                    val rest = if (event.actionIndex == 0) 1 else 0
                    restX = event.getX(rest)
                    restY = event.getY(rest)
                    centerX = Float.NaN
                } else if (twoFingers == TwoFingers.SCROLL || twoFingers == TwoFingers.ZOOM) {
                    if (twoFingers == TwoFingers.SCROLL && event.eventTime - sampledAt <= FLING_GAP_MILLIS) {
                        fling()
                    } else {
                        endTwoFingers()
                    }
                    ignored = true
                }
            }
            MotionEvent.ACTION_MOVE -> if (!ignored) {
                if (twoFingers != TwoFingers.NONE) {
                    twoFingersMoved(event)
                } else if (moved || hypot(event.x - downX, event.y - downY) > slop) {
                    if (!moved) {
                        moved = true
                        stopHold()
                    }
                    val speed = POINTER_SPEED
                    placePointer(pointer.x + (event.x - lastX) * speed, pointer.y + (event.y - lastY) * speed)
                    lastX = event.x
                    lastY = event.y
                    seat.motion(pointer.x, pointer.y)
                }
            }
            MotionEvent.ACTION_UP -> {
                stopHold()
                if (!ignored) {
                    val tap = event.eventTime - downTime <= TAP_MILLIS
                    when {
                        twoFingers == TwoFingers.UNDECIDED && tap && fingers == 2 -> click(DesktopInput.BTN_RIGHT)
                        twoFingers != TwoFingers.NONE -> endTwoFingers()
                        pressed -> seat.button(DesktopInput.BTN_LEFT, false)
                        !moved && tap -> click(DesktopInput.BTN_LEFT)
                    }
                }
                pressed = false
                fingers = 0
            }
        }
    }

    /** They scroll, or zoom if they first move apart or together rather than along. */
    private fun twoFingersMoved(event: MotionEvent) {
        if (event.pointerCount < 2) {
            if (twoFingers == TwoFingers.UNDECIDED && hypot(event.x - restX, event.y - restY) > slop) ignored = true
            return
        }
        if (centerX.isNaN()) {
            baseline(event, fresh = false)
            return
        }
        val x = (event.getX(0) + event.getX(1)) / 2
        val y = (event.getY(0) + event.getY(1)) / 2
        val apart = hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1))
        val millis = (event.eventTime - sampledAt).coerceAtLeast(1)
        sampledAt = event.eventTime
        val dx = x - centerX
        val dy = y - centerY
        if (twoFingers == TwoFingers.UNDECIDED) {
            travel += hypot(dx, dy)
            if (abs(apart - startSpread) > 2 * slop && abs(apart - startSpread) > travel) {
                twoFingers = TwoFingers.ZOOM
                zoomed = 0f
                seat.key(KEY_LEFTCTRL, true)
            } else if (travel > slop) {
                twoFingers = TwoFingers.SCROLL
            }
        }
        when (twoFingers) {
            TwoFingers.SCROLL -> {
                // The content follows the fingers, as on Android.
                seat.scroll(-dx, -dy, false)
                if (sampled && millis < FLING_GAP_MILLIS) {
                    speedX = speedX * SPEED_SMOOTHING + (-dx / millis) * (1 - SPEED_SMOOTHING)
                    speedY = speedY * SPEED_SMOOTHING + (-dy / millis) * (1 - SPEED_SMOOTHING)
                } else {
                    speedX = -dx / millis
                    speedY = -dy / millis
                }
                sampled = true
            }
            TwoFingers.ZOOM -> zoom(apart)
            else -> {}
        }
        centerX = x
        centerY = y
    }

    /** Where the fingers are now, which their next move goes from; [fresh] for a gesture's first two. */
    private fun baseline(event: MotionEvent, fresh: Boolean) {
        if (event.pointerCount < 2) return
        centerX = (event.getX(0) + event.getX(1)) / 2
        centerY = (event.getY(0) + event.getY(1)) / 2
        sampledAt = event.eventTime
        if (fresh) {
            travel = 0f
            startSpread = hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1))
            sampled = false
            speedX = 0f
            speedY = 0f
        }
    }

    /** A wheel step up (in) or down (out) with Control held, for each [ZOOM_STEP] the fingers' spread grows or shrinks. */
    private fun zoom(apart: Float) {
        if (startSpread <= 0f || apart <= 0f) return
        val steps = ln(apart / startSpread) / ln(ZOOM_STEP)
        while (steps - zoomed >= 1) {
            seat.wheel(-120)
            zoomed++
        }
        while (zoomed - steps >= 1) {
            seat.wheel(120)
            zoomed--
        }
    }

    private fun endTwoFingers() {
        when (twoFingers) {
            TwoFingers.SCROLL -> seat.scroll(0f, 0f, true)
            TwoFingers.ZOOM -> seat.key(KEY_LEFTCTRL, false)
            else -> {}
        }
        twoFingers = TwoFingers.NONE
    }

    /** The scroll slows down on its own after the fingers left, unless it was slow. */
    private fun fling() {
        twoFingers = TwoFingers.NONE
        if (hypot(speedX, speedY) < FLING_MIN_SPEED) {
            seat.scroll(0f, 0f, true)
            return
        }
        val decay = exp(-FRAME_MILLIS / FLING_DECAY_MILLIS)
        fun frame() {
            seat.scroll(speedX * FRAME_MILLIS, speedY * FRAME_MILLIS, false)
            speedX *= decay
            speedY *= decay
            if (hypot(speedX, speedY) < FLING_END_SPEED) {
                cancelFling = null
                seat.scroll(0f, 0f, true)
            } else {
                cancelFling = timer.after(FRAME_MILLIS.toLong(), ::frame)
            }
        }
        frame()
    }

    private fun stopFling() {
        val cancel = cancelFling ?: return
        cancel()
        cancelFling = null
        seat.scroll(0f, 0f, true)
    }

    private fun click(button: Int) {
        seat.button(button, true)
        seat.button(button, false)
    }

    private fun placePointer(x: Float, y: Float) {
        pointer.x = x.coerceIn(0f, maxOf(width - 1, 0f))
        pointer.y = y.coerceIn(0f, maxOf(height - 1, 0f))
    }

    private fun stopHold() {
        cancelHold?.invoke()
        cancelHold = null
    }

    private enum class TwoFingers { NONE, UNDECIDED, SCROLL, ZOOM }

    companion object {
        const val HOLD_MILLIS = 500L
        const val TAP_MILLIS = 250L

        /** The touchpad's pointer moves this much further than the finger. */
        const val POINTER_SPEED = 1.5f

        /** Each wheel step of a pinch: the fingers this many times further apart, or closer. */
        const val ZOOM_STEP = 1.25f

        const val FRAME_MILLIS = 16f
        const val FLING_DECAY_MILLIS = 325f

        /** In pixels a millisecond. */
        const val FLING_MIN_SPEED = 0.3f
        const val FLING_END_SPEED = 0.05f

        /** A pause this long before the fingers leave stops a fling. */
        const val FLING_GAP_MILLIS = 100L
        const val SPEED_SMOOTHING = 0.5f

        const val KEY_LEFTCTRL = 29
    }
}
