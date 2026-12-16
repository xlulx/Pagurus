package io.github.xlulx.pagurus.desktop

import android.app.Activity
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.Display
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PointerIcon
import android.view.RoundedCorner
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView

/**
 * The compositor's screen, full screen. Touch acts as a mouse with one button. Back (the side swipe) opens the
 * desktop's menu.
 */
class DesktopActivity : Activity(), SurfaceHolder.Callback {
    private var scale = 1
    private var surfaceView: SurfaceView? = null
    private var keyboard: DesktopKeyboard? = null
    private var menu: DesktopMenu? = null

    private val keyboardForField = KeyboardForField()
    private var textFieldListener: ((TextField?) -> Unit)? = null
    private val hideForField = Runnable { if (keyboardForField.hide(Compositor.textField)) keyboard?.hide() }

    /** A text field still focused from before, which the keyboard comes up for once the window has the focus. */
    private var restoreField = true

    /** Where the desktop was last touched, in its pixels: what stays in sight above the keyboard. */
    private var lastY = 0f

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
        surfaceView = view
        view.holder.addCallback(this)
        view.isFocusable = true
        view.isFocusableInTouchMode = true
        // The compositor draws the clients' cursor.
        view.pointerIcon = PointerIcon.getSystemIcon(this, PointerIcon.TYPE_NULL)
        view.setOnTouchListener { _, event -> onPointer(event) }
        view.setOnGenericMotionListener { _, event -> onPointer(event) }
        // The desktop is drawn only where the whole screen is visible; the rest stays black.
        val frame = FrameLayout(this)
        frame.setBackgroundColor(Color.BLACK)
        frame.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val keyboard = DesktopKeyboard(this, Compositor::type) { Compositor.typingReader }
        this.keyboard = keyboard
        frame.addView(keyboard, FrameLayout.LayoutParams(1, 1))
        // Listening first: a change after the field is read then comes after it.
        val listener = { field: TextField? -> runOnUiThread { textFieldChanged(field) } }
        textFieldListener = listener
        Compositor.textFieldListener = listener
        keyboard.textFieldChanged(Compositor.textField)
        restoreField = true
        val menu = DesktopMenu(this, DesktopMenuActions(keyboard = ::toggleKeyboard, scale = { host?.setScale(it) },
            leave = ::finish))
        this.menu = menu
        frame.setOnApplyWindowInsetsListener { v, insets ->
            val safe = safeInsets(insets)
            v.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            v.post(::pan)
            insets
        }
        // The menu covers the whole screen, the safe area's padding aside.
        val root = FrameLayout(this)
        root.addView(frame)
        root.addView(menu)
        setContentView(root)
        // The desktop slides up under the keyboard itself (pan) rather than Android moving the window. Before 11 only
        // the visible frame tells where the keyboard is, and only when the window may pan: the keyboard's view is at
        // the top, so it never has to.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        } else {
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN)
            root.viewTreeObserver.addOnGlobalLayoutListener(::pan)
        }
        view.requestFocus()
        fullScreen()
    }

    override fun onDestroy() {
        if (Compositor.textFieldListener === textFieldListener) Compositor.textFieldListener = null
        keyboard?.removeCallbacks(hideForField)
        super.onDestroy()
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
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            menu?.let { if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) toggleMenu(it) }
            return menu != null || super.dispatchKeyEvent(event)
        }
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

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && restoreField) {
            restoreField = false
            Compositor.textField?.let(::textFieldChanged)
        }
    }

    private fun toggleKeyboard() {
        keyboardForField.toggled()
        keyboard?.toggle()
    }

    private fun textFieldChanged(field: TextField?) {
        val keyboard = keyboard ?: return
        if (isDestroyed) return
        keyboard.textFieldChanged(field)
        keyboard.removeCallbacks(hideForField)
        when (keyboardForField.fieldChanged(field, keyboard.visible)) {
            KeyboardForField.Action.SHOW -> keyboard.show()
            KeyboardForField.Action.HIDE_LATER -> keyboard.postDelayed(hideForField, FIELD_HIDE_DELAY_MS)
            KeyboardForField.Action.NONE -> {}
        }
    }

    // Without pagurus-input (on the screen for terminal apps, say) typing would go nowhere.
    private fun toggleMenu(menu: DesktopMenu) = if (menu.opened) {
        menu.close()
    } else {
        menu.open(host, keyboard = Compositor.typingReader != Compositor.NO_READER || keyboard?.shown == true)
    }

    /** While the keyboard covers part of the desktop, slides it up to keep where it was last touched in sight. */
    private fun pan() {
        val view = surfaceView ?: return
        val covered = if (keyboard?.shown == true) keyboardCover(view) else 0
        view.translationY = -DesktopInput.keyboardPan(lastY, view.height, covered)
    }

    private fun keyboardCover(view: View): Int {
        val at = IntArray(2)
        val visibleBottom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val ime = view.rootWindowInsets?.getInsets(WindowInsets.Type.ime())?.bottom ?: return 0
            if (ime <= 0) return 0
            view.getLocationInWindow(at)
            view.rootView.height - ime
        } else {
            val visible = Rect()
            view.getWindowVisibleDisplayFrame(visible)
            view.getLocationOnScreen(at)
            visible.bottom
        }
        val top = at[1] - view.translationY.toInt()
        return (top + view.height - visibleBottom).coerceIn(0, view.height)
    }

    private fun onPointer(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            lastY = event.y
            keyboard?.desktopTouched()
        }
        return if (event.isFromSource(InputDevice.SOURCE_MOUSE)) onMouse(event) else onTouch(event)
    }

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

    private fun safeInsets(insets: WindowInsets): SafeArea.Edges {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return SafeArea.Edges()
        val cutout = insets.displayCutout ?: return SafeArea.Edges()
        val safe = SafeArea.Edges(cutout.safeInsetLeft, cutout.safeInsetTop, cutout.safeInsetRight, cutout.safeInsetBottom)
        val waterfall = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            cutout.waterfallInsets.let { SafeArea.Edges(it.left, it.top, it.right, it.bottom) }
        } else {
            SafeArea.Edges()
        }
        val corners = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            fun radius(position: Int) = insets.getRoundedCorner(position)?.radius ?: 0
            SafeArea.Corners(
                radius(RoundedCorner.POSITION_TOP_LEFT),
                radius(RoundedCorner.POSITION_TOP_RIGHT),
                radius(RoundedCorner.POSITION_BOTTOM_RIGHT),
                radius(RoundedCorner.POSITION_BOTTOM_LEFT),
            )
        } else {
            SafeArea.Corners()
        }
        return SafeArea.insets(safe, waterfall, corners)
    }

    private fun currentDisplay(): Display =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display!! else @Suppress("DEPRECATION") windowManager.defaultDisplay

    private fun fullScreen() {
        // Over the cutout and curved edges on every side; safeInsets keeps the desktop off them.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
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

    companion object {
        /** Set by the app: what the menu changes there. */
        @Volatile
        var host: DesktopHost? = null

        // Long enough for the focus to move from one text field to the next.
        private const val FIELD_HIDE_DELAY_MS = 300L
    }
}
