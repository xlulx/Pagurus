package io.github.xlulx.pagurus.desktop

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.view.Display
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PointerIcon
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.TextView

/** The compositor's screen, full screen. Touch acts as a mouse with one button. */
class DesktopActivity : Activity(), SurfaceHolder.Callback {
    private var scale = 1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        scale = DesktopInput.scale(resources.displayMetrics.density)
        val metrics = resources.displayMetrics
        val refreshMhz = (currentDisplay().refreshRate * 1000).toInt()
        if (!Compositor.start(this, metrics.widthPixels, metrics.heightPixels, scale, refreshMhz)) {
            setContentView(TextView(this).apply { setText(R.string.desktop_failed) })
            return
        }
        val view = SurfaceView(this)
        view.holder.addCallback(this)
        view.isFocusable = true
        view.isFocusableInTouchMode = true
        // The compositor draws the clients' cursor.
        view.pointerIcon = PointerIcon.getSystemIcon(this, PointerIcon.TYPE_NULL)
        view.setOnTouchListener { _, event -> onPointer(event) }
        view.setOnGenericMotionListener { _, event -> onPointer(event) }
        setContentView(view)
        view.requestFocus()
        fullScreen()
    }

    override fun surfaceCreated(holder: SurfaceHolder) {}

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        Compositor.resize(width, height, scale)
        Compositor.setSurface(holder.surface)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        Compositor.setSurface(null)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN && event.action != KeyEvent.ACTION_UP) return super.dispatchKeyEvent(event)
        return when (DesktopInput.keyAction(event.scanCode, event.repeatCount, event.isSystem)) {
            DesktopInput.KeyAction.FORWARD -> {
                Compositor.key(event.scanCode, event.action == KeyEvent.ACTION_DOWN)
                true
            }
            DesktopInput.KeyAction.SWALLOW -> true
            DesktopInput.KeyAction.PASS -> super.dispatchKeyEvent(event)
        }
    }

    private fun onPointer(event: MotionEvent): Boolean =
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) onMouse(event) else onTouch(event)

    private fun onMouse(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_MOVE,
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP -> Compositor.pointerMotion(event.x, event.y)
            MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_BUTTON_RELEASE -> {
                val button = DesktopInput.mouseButton(event.actionButton)
                if (button != 0) Compositor.pointerButton(button, event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS)
            }
            MotionEvent.ACTION_SCROLL -> {
                val (vertical, horizontal) = DesktopInput.scroll120(
                    event.getAxisValue(MotionEvent.AXIS_VSCROLL),
                    event.getAxisValue(MotionEvent.AXIS_HSCROLL),
                )
                Compositor.pointerAxis(vertical, horizontal)
            }
            else -> return false
        }
        return true
    }

    /** The first finger only. */
    private fun onTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                Compositor.pointerMotion(event.x, event.y)
                Compositor.pointerButton(DesktopInput.BTN_LEFT, true)
            }
            MotionEvent.ACTION_MOVE -> Compositor.pointerMotion(event.getX(0), event.getY(0))
            MotionEvent.ACTION_UP -> {
                Compositor.pointerMotion(event.x, event.y)
                Compositor.pointerButton(DesktopInput.BTN_LEFT, false)
            }
            MotionEvent.ACTION_CANCEL -> Compositor.pointerButton(DesktopInput.BTN_LEFT, false)
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> {}
            else -> return false
        }
        return true
    }

    private fun currentDisplay(): Display =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display!! else @Suppress("DEPRECATION") windowManager.defaultDisplay

    private fun fullScreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
    }
}
