package io.github.xlulx.pagurus.desktop

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** What the desktop's menu changes in the app: the scale and Plasma's shell. */
interface DesktopHost {
    /** null is Auto: one that fits the screen. */
    val scales: List<Float?>

    /** The one chosen last, kept or still to be applied. */
    val scale: Float?

    fun setScale(scale: Float?)

    /** Plasma's mobile shell, rather than its desktop one. */
    val mobileShell: Boolean

    /** From the mobile shell to the desktop one, or back; [done] once [mobileShell] is the new one. */
    fun switchShell(done: () -> Unit)
}

/** The mobile shell turns with the phone, as Android's rotation lock allows; the desktop one stays landscape. */
fun desktopOrientation(mobileShell: Boolean): Int =
    if (mobileShell) ActivityInfo.SCREEN_ORIENTATION_FULL_USER else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE

/** What the menu's items do. */
class DesktopMenuActions(
    val keyboard: () -> Unit,
    val touch: (TouchMode) -> Unit,
    val scale: (Float?) -> Unit,
    val leave: () -> Unit,
    val shellSwitched: () -> Unit = {},
)

/**
 * The desktop's menu, over it: the keyboard (when it can type), what touch is, the scale and shell (when a host is
 * there) and leaving.
 */
@SuppressLint("ViewConstructor")
class DesktopMenu(context: Context, private val actions: DesktopMenuActions) : FrameLayout(context) {
    private val panel = LinearLayout(context)

    init {
        setBackgroundColor(SCRIM)
        visibility = GONE
        isClickable = true
        setOnClickListener { close() }
        panel.orientation = LinearLayout.VERTICAL
        panel.background = rounded(PANEL, dp(20))
        panel.setPadding(dp(8), dp(8), dp(8), dp(8))
        panel.isClickable = true
        // On a short screen the panel scrolls.
        val scroll = ScrollView(context)
        scroll.addView(panel)
        addView(scroll, LayoutParams(dp(PANEL_WIDTH_DP), LayoutParams.WRAP_CONTENT, Gravity.START or Gravity.CENTER_VERTICAL)
            .apply {
                marginStart = dp(16)
                topMargin = dp(16)
                bottomMargin = dp(16)
            })
    }

    val opened: Boolean
        get() = visibility == VISIBLE

    fun open(host: DesktopHost?, keyboard: Boolean, touch: TouchMode) {
        panel.removeAllViews()
        if (keyboard) panel.addView(item(R.drawable.ic_keyboard, R.string.desktop_menu_keyboard) { close(); actions.keyboard() })
        panel.addView(item(R.drawable.ic_touch_app, R.string.desktop_menu_touch, null))
        panel.addView(chips(TouchMode.entries.map { context.getString(touchLabel(it)) }, TouchMode.entries.indexOf(touch)) {
            val mode = TouchMode.entries[it]
            if (mode != touch) actions.touch(mode)
        })
        if (host != null) {
            panel.addView(item(R.drawable.ic_fit_screen, R.string.desktop_menu_scale, null))
            val scales = host.scales
            val labels = scales.map { it?.let(::scaleLabel) ?: context.getString(R.string.desktop_menu_scale_auto) }
            panel.addView(chips(labels, scales.indexOf(host.scale)) {
                val scale = scales[it]
                if (scale != host.scale) actions.scale(scale)
            })
            panel.addView(item(R.drawable.ic_devices, R.string.desktop_menu_shell) { close(); host.switchShell(actions.shellSwitched) })
        }
        panel.addView(item(R.drawable.ic_logout, R.string.desktop_menu_leave) { close(); actions.leave() })
        visibility = VISIBLE
    }

    fun close() {
        visibility = GONE
    }

    private fun item(icon: Int, label: Int, onClick: (() -> Unit)?): View {
        val row = LinearLayout(context)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.minimumHeight = dp(52)
        row.setPadding(dp(16), 0, dp(16), 0)
        row.addView(ImageView(context).apply {
            setImageResource(icon)
            imageTintList = ColorStateList.valueOf(ON_PANEL)
        }, LinearLayout.LayoutParams(dp(24), dp(24)))
        row.addView(TextView(context).apply {
            setText(label)
            setTextColor(ON_PANEL)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(16) })
        if (onClick != null) {
            val ripple = TypedValue()
            context.theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)
            row.foreground = context.getDrawable(ripple.resourceId)
            row.setOnClickListener { onClick() }
        }
        return row
    }

    /** One chip for each label, [selected] marked; [pick] has the tapped one's index. */
    private fun chips(labels: List<String>, selected: Int, pick: (Int) -> Unit): View {
        val row = LinearLayout(context)
        row.orientation = LinearLayout.HORIZONTAL
        row.setPadding(dp(16), 0, dp(16), dp(8))
        labels.forEachIndexed { index, label ->
            val selected = index == selected
            row.addView(TextView(context).apply {
                text = label
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(if (selected) ON_SELECTED else ON_PANEL)
                background = rounded(if (selected) SELECTED else CHIP, dp(10))
                isSelected = selected
                setOnClickListener {
                    close()
                    pick(index)
                }
            }, LinearLayout.LayoutParams(0, dp(36), 1f).apply { marginEnd = dp(6) })
        }
        return row
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius.toFloat()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val PANEL_WIDTH_DP = 300
        val SCRIM = Color.argb(0x66, 0, 0, 0)
        val PANEL = Color.rgb(0x1D, 0x22, 0x26)
        val ON_PANEL = Color.rgb(0xE1, 0xE6, 0xEB)
        val CHIP = Color.rgb(0x2C, 0x33, 0x39)
        val SELECTED = Color.rgb(0xA9, 0xDA, 0xFE)
        val ON_SELECTED = Color.rgb(0x15, 0x4E, 0x6C)
    }
}

private fun touchLabel(mode: TouchMode): Int = when (mode) {
    TouchMode.DIRECT -> R.string.desktop_menu_touch_direct
    TouchMode.TOUCHPAD -> R.string.desktop_menu_touch_touchpad
}

/** 1.5 as "1.5×", 2 as "2×". */
fun scaleLabel(scale: Float): String = if (scale % 1f == 0f) "${scale.toInt()}×" else "$scale×"
