package com.bg5jum.dualkeyboard.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.bg5jum.dualkeyboard.hid.KeyCodes as K
import com.bg5jum.dualkeyboard.hid.Modifier as M
import com.bg5jum.dualkeyboard.input.InputController
import com.bg5jum.dualkeyboard.settings.AppSettings
import com.bg5jum.dualkeyboard.settings.KeyboardLayoutMode

/**
 * 全尺寸 PC 键盘视图，支持标准全键盘与横屏/平板分体拇指键盘两种排布。
 * 按下/松开分别发送，长按由电脑端自动连发。
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class KeyboardView(context: Context, private val input: InputController) : LinearLayout(context) {

    /** usage 为普通键码；modifier 非 0 时表示修饰键。 */
    private data class Key(val label: String, val usage: Int = 0, val weight: Float = 1f, val modifier: Int = 0)

    private val standardRows: List<List<Key>> = listOf(
        listOf(Key("Esc", K.ESC)) + (1..12).map { Key("F$it", K.f(it)) } + Key("Del", K.DELETE),
        listOf(Key("`", K.GRAVE)) + "1234567890".map { Key("$it", K.digit(it)) } +
            listOf(Key("-", K.MINUS), Key("=", K.EQUAL), Key("⌫", K.BACKSPACE, 1.5f)),
        listOf(Key("Tab", K.TAB, 1.5f)) + "qwertyuiop".map { Key("$it", K.letter(it)) } +
            listOf(Key("[", K.LEFT_BRACKET), Key("]", K.RIGHT_BRACKET), Key("\\", K.BACKSLASH)),
        listOf(Key("Caps", K.CAPS_LOCK, 1.75f)) + "asdfghjkl".map { Key("$it", K.letter(it)) } +
            listOf(Key(";", K.SEMICOLON), Key("'", K.QUOTE), Key("Enter", K.ENTER, 2f)),
        listOf(Key("Shift", weight = 2.25f, modifier = M.LEFT_SHIFT)) + "zxcvbnm".map { Key("$it", K.letter(it)) } +
            listOf(
                Key(",", K.COMMA), Key(".", K.PERIOD), Key("/", K.SLASH),
                Key("Shift", weight = 1.5f, modifier = M.RIGHT_SHIFT), Key("↑", K.UP),
            ),
        listOf(
            Key("Ctrl", weight = 1.25f, modifier = M.LEFT_CTRL),
            Key("Win⌘", weight = 1.25f, modifier = M.LEFT_GUI),
            Key("Alt", weight = 1.25f, modifier = M.LEFT_ALT),
            Key("Space", K.SPACE, 5f),
            Key("Alt", weight = 1.25f, modifier = M.RIGHT_ALT),
            Key("Ctrl", weight = 1.25f, modifier = M.RIGHT_CTRL),
            Key("←", K.LEFT), Key("↓", K.DOWN), Key("→", K.RIGHT),
        ),
    )

    /** 分体键盘左右手区域：双拇指区各配独立 Space，中间留出人体工学空隙。 */
    private val splitLeftRows: List<List<Key>> = listOf(
        listOf(Key("Esc", K.ESC)) + (1..6).map { Key("F$it", K.f(it)) },
        listOf(Key("`", K.GRAVE)) + "123456".map { Key("$it", K.digit(it)) },
        listOf(Key("Tab", K.TAB, 1.5f)) + "qwert".map { Key("$it", K.letter(it)) },
        listOf(Key("Caps", K.CAPS_LOCK, 1.75f)) + "asdfg".map { Key("$it", K.letter(it)) },
        listOf(Key("Shift", weight = 2.0f, modifier = M.LEFT_SHIFT)) + "zxcvb".map { Key("$it", K.letter(it)) },
        listOf(
            Key("Ctrl", weight = 1.25f, modifier = M.LEFT_CTRL),
            Key("Win⌘", weight = 1.25f, modifier = M.LEFT_GUI),
            Key("Alt", weight = 1.25f, modifier = M.LEFT_ALT),
            Key("Space", K.SPACE, 3.0f),
        ),
    )

    private val splitRightRows: List<List<Key>> = listOf(
        (7..12).map { Key("F$it", K.f(it)) } + Key("Del", K.DELETE, 1.5f),
        "7890".map { Key("$it", K.digit(it)) } + listOf(Key("-", K.MINUS), Key("=", K.EQUAL), Key("⌫", K.BACKSPACE, 1.5f)),
        "yuiop".map { Key("$it", K.letter(it)) } + listOf(Key("[", K.LEFT_BRACKET), Key("]", K.RIGHT_BRACKET), Key("\\", K.BACKSLASH)),
        "hjkl".map { Key("$it", K.letter(it)) } + listOf(Key(";", K.SEMICOLON), Key("'", K.QUOTE), Key("Enter", K.ENTER, 2f)),
        "nm".map { Key("$it", K.letter(it)) } + listOf(
            Key(",", K.COMMA), Key(".", K.PERIOD), Key("/", K.SLASH),
            Key("Shift", weight = 1.5f, modifier = M.RIGHT_SHIFT), Key("↑", K.UP),
        ),
        listOf(
            Key("Space", K.SPACE, 2.5f),
            Key("Alt", weight = 1.25f, modifier = M.RIGHT_ALT),
            Key("Ctrl", weight = 1.25f, modifier = M.RIGHT_CTRL),
            Key("←", K.LEFT), Key("↓", K.DOWN), Key("→", K.RIGHT),
        ),
    )

    private val modifierKeys = mutableListOf<Pair<Int, GradientDrawable>>()
    private val normalKeyBackgrounds = mutableListOf<GradientDrawable>()
    private val allKeyViews = mutableListOf<TextView>()

    var hapticEnabled: Boolean = true
    private var keyHeightDp: Int = AppSettings.DEFAULT_KEY_HEIGHT_DP
    private var layoutMode: KeyboardLayoutMode = KeyboardLayoutMode.STANDARD
    private var builtSplit: Boolean? = null
    private var builtCompact: Boolean? = null

    init {
        orientation = VERTICAL
        setBackgroundColor(Color.parseColor("#1E1F22"))
        input.onModifiersChanged = { latched, locked -> refreshModifiers(latched, locked) }
        rebuildLayout(force = true)
    }

    /** 复位所有普通键的按下视觉状态（如 onPause 调用 releaseAll 时）。 */
    fun resetPressed() {
        runOnUi { normalKeyBackgrounds.forEach { it.setColor(KEY_COLOR) } }
    }

    /** 应用设置页的按键高度、震动反馈与分体布局模式。 */
    fun applySettings(keyHeightDp: Int, haptic: Boolean, mode: KeyboardLayoutMode = layoutMode) {
        this.hapticEnabled = haptic
        this.keyHeightDp = keyHeightDp
        this.layoutMode = mode
        if (!rebuildLayout(force = false)) {
            val h = dp(keyHeightDp)
            allKeyViews.forEach { v ->
                val lp = v.layoutParams as? LayoutParams ?: return@forEach
                if (lp.height != h) {
                    lp.height = h
                    v.layoutParams = lp
                }
            }
        }
    }

    /** 屏幕方向或窗口尺寸变化时调用，按需在标准/紧凑/分体布局间无缝切换。 */
    fun onScreenConfigChanged() {
        rebuildLayout(force = false)
    }

    private fun rebuildLayout(force: Boolean): Boolean {
        val cfg = resources.configuration
        val isLandscape = cfg.orientation == Configuration.ORIENTATION_LANDSCAPE
        val widthDp = cfg.screenWidthDp
        val split = layoutMode.shouldSplit(isLandscape, widthDp)
        val compact = widthDp < 520
        if (!force && builtSplit == split && builtCompact == compact) return false

        builtSplit = split
        builtCompact = compact
        removeAllViews()
        modifierKeys.clear()
        normalKeyBackgrounds.clear()
        allKeyViews.clear()

        val gap = dp(if (compact) 2 else 3)
        val keyHeight = dp(keyHeightDp)
        setPadding(gap, gap, gap, gap)

        if (split) {
            val splitContainer = LinearLayout(context).apply { orientation = HORIZONTAL }
            val leftCol = buildHalfColumn(splitLeftRows, keyHeight, gap, compact)
            val rightCol = buildHalfColumn(splitRightRows, keyHeight, gap, compact)
            val centerGapWeight = when {
                compact -> 1.0f
                widthDp >= 840 -> 3.4f
                else -> 2.2f
            }
            splitContainer.addView(leftCol, LayoutParams(0, LayoutParams.WRAP_CONTENT, 7.0f))
            splitContainer.addView(View(context), LayoutParams(0, LayoutParams.MATCH_PARENT, centerGapWeight))
            splitContainer.addView(rightCol, LayoutParams(0, LayoutParams.WRAP_CONTENT, 8.0f))
            addView(splitContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        } else {
            standardRows.forEach { row ->
                addView(buildRow(row, keyHeight, gap, compact), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            }
        }
        refreshModifiers(input.latched, input.locked)
        return true
    }

    private fun buildHalfColumn(rows: List<List<Key>>, keyHeight: Int, gap: Int, compact: Boolean) =
        LinearLayout(context).apply {
            orientation = VERTICAL
            rows.forEach { row ->
                addView(buildRow(row, keyHeight, gap, compact), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            }
        }

    private fun buildRow(row: List<Key>, keyHeight: Int, gap: Int, compact: Boolean) =
        LinearLayout(context).apply {
            orientation = HORIZONTAL
            row.forEach { key ->
                addView(
                    makeKey(key, compact),
                    LayoutParams(0, keyHeight, key.weight).apply { setMargins(gap, gap, gap, gap) },
                )
            }
        }

    private fun makeKey(key: Key, compact: Boolean) = TextView(context).apply {
        text = key.label
        gravity = Gravity.CENTER
        maxLines = 1
        setTextColor(Color.WHITE)
        val sp = when {
            compact && key.label.length > 2 -> 9.5f
            compact -> 12f
            key.label.length > 2 -> 12f
            else -> 16f
        }
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        isAllCaps = false
        val bg = keyBackground(KEY_COLOR)
        background = bg
        allKeyViews += this
        if (key.modifier != 0) modifierKeys += key.modifier to bg
        else normalKeyBackgrounds += bg
        setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (hapticEnabled) v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    if (key.modifier != 0) input.toggleModifier(key.modifier)
                    else { bg.setColor(PRESSED_COLOR); input.keyDown(key.usage) }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (key.modifier == 0) {
                    bg.setColor(KEY_COLOR); input.keyUp(key.usage)
                }
            }
            true
        }
    }

    private fun refreshModifiers(latched: Int, locked: Int) {
        runOnUi {
            modifierKeys.forEach { (bit, bg) ->
                bg.setColor(
                    when {
                        locked and bit != 0 -> LOCKED_COLOR
                        latched and bit != 0 -> LATCHED_COLOR
                        else -> KEY_COLOR
                    },
                )
            }
        }
    }

    private fun runOnUi(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else post(block)
    }

    private fun keyBackground(color: Int) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(6).toFloat()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        private val KEY_COLOR = Color.parseColor("#3A3B3F")
        private val PRESSED_COLOR = Color.parseColor("#5A5C63")
        private val LATCHED_COLOR = Color.parseColor("#2F6FDB") // 单次
        private val LOCKED_COLOR = Color.parseColor("#C2571A")  // 锁定
    }
}
