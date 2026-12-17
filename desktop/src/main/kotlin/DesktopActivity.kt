package io.github.xlulx.pagurus.desktop

import android.app.Activity
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Gravity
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
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView

/**
 * The compositor's screen, full screen. Touch acts as a mouse with one button; while the keyboard is up, two fingers
 * slide the desktop under it. Back (the side swipe) opens the desktop's menu.
 */
class DesktopActivity : Activity(), SurfaceHolder.Callback {
    private var scale = 1
    private var surfaceView: SurfaceView? = null
    private var keyboard: DesktopKeyboard? = null
    private var menu: DesktopMenu? = null
    private var loading: View? = null
    private val handler = Handler(Looper.getMainLooper())

    private var textFieldListener: ((TextField?) -> Unit)? = null

    /** Where the desktop was last touched, in its pixels: what stays in sight above the keyboard. */
    private var lastY = 0f

    /** How far two fingers have slid the desktop up under the keyboard; null until they do. */
    private var dragged: Float? = null
    private var dragging = false

    /** Where the two fingers were, in the frame's pixels; NaN after a finger came or went. */
    private var dragY = Float.NaN

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        host?.let { requestedOrientation = desktopOrientation(it.mobileShell) }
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
        val listener = { field: TextField? -> runOnUiThread { if (!isDestroyed) keyboard.textFieldChanged(field) } }
        textFieldListener = listener
        Compositor.textFieldListener = listener
        keyboard.textFieldChanged(Compositor.textField)
        val menu = DesktopMenu(this, DesktopMenuActions(keyboard = keyboard::toggle, scale = { host?.setScale(it) },
            leave = ::finish, shellSwitched = ::shellSwitched))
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
        val loading = loadingView()
        this.loading = loading
        root.addView(loading)
        root.addView(menu)
        setContentView(root)
        watchStart()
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
        handler.removeCallbacksAndMessages(null)
        if (Compositor.textFieldListener === textFieldListener) Compositor.textFieldListener = null
        super.onDestroy()
    }

    /** Over the desktop's screen, black until its shell draws, while the host says it is starting. */
    private fun loadingView(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setBackgroundColor(Color.BLACK)
        isClickable = true
        visibility = if (host?.starting == true) View.VISIBLE else View.GONE
        addView(ProgressBar(this@DesktopActivity))
        addView(TextView(this@DesktopActivity).apply {
            setText(R.string.desktop_starting)
            setTextColor(Color.WHITE)
            setPadding(0, (16 * resources.displayMetrics.density).toInt(), 0, 0)
        })
    }

    private fun watchStart() {
        val view = loading ?: return
        if (host?.starting == true) {
            view.visibility = View.VISIBLE
            handler.postDelayed(::watchStart, START_POLL_MS)
        } else {
            view.visibility = View.GONE
        }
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

    // Without pagurus-input (on the screen for terminal apps, say) typing would go nowhere.
    private fun toggleMenu(menu: DesktopMenu) = if (menu.opened) {
        menu.close()
    } else {
        menu.open(host, keyboard = Compositor.typingReader != Compositor.NO_READER || keyboard?.shown == true)
    }

    /**
     * While the keyboard covers part of the desktop, slides it up to keep where it was last touched in sight, or as
     * far as two fingers slid it.
     */
    private fun pan() {
        val view = surfaceView ?: return
        val covered = if (keyboard?.shown == true) keyboardCover(view) else 0
        if (covered == 0) dragged = null
        val pan = dragged?.coerceIn(0f, covered.toFloat()) ?: DesktopInput.keyboardPan(lastY, view.height, covered)
        view.translationY = -pan
    }

    /** Two fingers slide the desktop under the keyboard by [dy], within what it covers. */
    private fun drag(dy: Float) {
        val view = surfaceView ?: return
        val covered = if (keyboard?.shown == true) keyboardCover(view) else 0
        if (covered == 0) return
        val pan = DesktopInput.dragPan(-view.translationY, dy, covered)
        dragged = pan
        view.translationY = -pan
    }

    /** The fingers' mean height in the frame's pixels, which the desktop's sliding does not move. */
    private fun fingersY(event: MotionEvent): Float =
        (0 until event.pointerCount).map(event::getY).average().toFloat() + (surfaceView?.translationY ?: 0f)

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
    /** While the keyboard is up, two fingers slide the desktop under it instead (the first one's press is let go). */
    private fun onTouch(event: MotionEvent): Boolean {
        if (dragging || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) return onTwoFingers(event)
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
            MotionEvent.ACTION_POINTER_UP -> {}
            else -> return false
        }
        return true
    }

    private fun onTwoFingers(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (!dragging && keyboard?.shown == true) {
                    dragging = true
                    Compositor.pointerButton(DesktopInput.BTN_LEFT, false)
                }
                dragY = Float.NaN
            }
            MotionEvent.ACTION_POINTER_UP -> dragY = Float.NaN
            MotionEvent.ACTION_MOVE -> {
                val y = fingersY(event)
                if (!dragY.isNaN() && event.pointerCount >= 2) drag(y - dragY)
                dragY = y
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragging = false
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

    private fun shellSwitched() {
        val host = host ?: return
        if (!isDestroyed) requestedOrientation = desktopOrientation(host.mobileShell)
    }

    companion object {
        private const val START_POLL_MS = 250L

        /** Set by the app: what the menu changes there. */
        @Volatile
        var host: DesktopHost? = null
    }
}
