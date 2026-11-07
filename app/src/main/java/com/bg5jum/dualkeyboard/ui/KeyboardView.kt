package com.bg5jum.dualkeyboard.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.widget.LinearLayout
import android.widget.TextView
import com.bg5jum.dualkeyboard.hid.KeyCodes as K
import com.bg5jum.dualkeyboard.hid.Modifier as M
import com.bg5jum.dualkeyboard.input.InputController

/** 全尺寸 PC 键盘布局。按下/松开分别发送，长按由电脑端自动连发。 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class KeyboardView(context: Context, private val input: InputController) : LinearLayout(context) {

    /** usage 为普通键码；modifier 非 0 时表示修饰键。 */
    private data class Key(val label: String, val usage: Int = 0, val weight: Float = 1f, val modifier: Int = 0)

    private val rows: List<List<Key>> = listOf(
        listOf(Key("Esc", K.ESC)) + (1..12).map { Key("F$it", K.f(it)) } + Key("Del", K.DELETE),
        listOf(Key("`", K.GRAVE)) + "1234567890".map { Key("$it", K.digit(it)) } +
            listOf(Key("-", K.MINUS), Key("=", K.EQUAL), Key("⌫", K.BACKSPACE, 1.5f)),
        listOf(Key("Tab", K.TAB, 1.5f)) + "qwertyuiop".map { Key("$it", K.letter(it)) } +
            listOf(Key("[", K.LEFT_BRACKET), Key("]", K.RIGHT_BRACKET), Key("\\", K.BACKSLASH)),
        listOf(Key("Caps", K.CAPS_LOCK, 1.75f)) + "asdfghjkl".map { Key("$it", K.letter(it)) } +
            listOf(Key(";", K.SEMICOLON), Key("'", K.QUOTE), Key("Enter", K.ENTER, 2f)),
        listOf(Key("Shift", weight = 2.25f, modifier = M.LEFT_SHIFT)) + "zxcvbnm".map { Key("$it", K.letter(it)) } +
            listOf(Key(",", K.COMMA), Key(".", K.PERIOD), Key("/", K.SLASH),
                Key("Shift", weight = 1.5f, modifier = M.RIGHT_SHIFT), Key("↑", K.UP)),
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

    private val modifierKeys = mutableListOf<Pair<Int, TextView>>()

    init {
        orientation = VERTICAL
        setBackgroundColor(Color.parseColor("#1E1F22"))
        val gap = dp(3)
        setPadding(gap, gap, gap, gap)
        rows.forEach { row ->
            val line = LinearLayout(context).apply { orientation = HORIZONTAL }
            row.forEach { key -> line.addView(makeKey(key), LayoutParams(0, dp(46), key.weight).apply { setMargins(gap, gap, gap, gap) }) }
            addView(line, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        input.onModifiersChanged = { latched, locked -> refreshModifiers(latched, locked) }
    }

    private fun makeKey(key: Key) = TextView(context).apply {
        text = key.label
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, if (key.label.length > 2) 12f else 16f)
        isAllCaps = false
        background = keyBackground(KEY_COLOR)
        if (key.modifier != 0) modifierKeys += key.modifier to this
        setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    if (key.modifier != 0) input.toggleModifier(key.modifier)
                    else { v.background = keyBackground(PRESSED_COLOR); input.keyDown(key.usage) }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (key.modifier == 0) {
                    v.background = keyBackground(KEY_COLOR); input.keyUp(key.usage)
                }
            }
            true
        }
    }

    private fun refreshModifiers(latched: Int, locked: Int) {
        modifierKeys.forEach { (bit, view) ->
            view.background = keyBackground(
                when {
                    locked and bit != 0 -> LOCKED_COLOR
                    latched and bit != 0 -> LATCHED_COLOR
                    else -> KEY_COLOR
                }
            )
        }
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
