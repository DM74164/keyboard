package com.bg5jum.dualkeyboard.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import com.bg5jum.dualkeyboard.hid.ConsumerUsage
import com.bg5jum.dualkeyboard.input.InputController
import com.bg5jum.dualkeyboard.settings.Shortcut
import com.bg5jum.dualkeyboard.settings.ShortcutStore

/**
 * 横向滚动的快捷工具栏：左侧多媒体键（上一曲/播放暂停/下一曲/静音/音量），
 * 右侧可自定义快捷键（点按触发，长按编辑或删除，末尾 + 新增）。
 */
@SuppressLint("ViewConstructor")
class QuickToolbarView(
    context: Context,
    private val input: InputController,
    private val onShortcutsChanged: () -> Unit = {},
) : HorizontalScrollView(context) {

    var hapticEnabled: Boolean = true

    private val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    init {
        isHorizontalScrollBarEnabled = false
        setBackgroundColor(Color.parseColor("#18191D"))
        val pad = dp(4)
        setPadding(pad, pad, pad, pad)
        addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        render(ShortcutStore.load(context))
    }

    fun render(shortcuts: List<Shortcut>) {
        row.removeAllViews()

        // 多媒体键区
        listOf(
            "⏮" to ConsumerUsage.PREV,
            "⏯" to ConsumerUsage.PLAY_PAUSE,
            "⏭" to ConsumerUsage.NEXT,
            "🔇" to ConsumerUsage.MUTE,
            "🔉" to ConsumerUsage.VOL_DOWN,
            "🔊" to ConsumerUsage.VOL_UP,
        ).forEach { (label, usage) ->
            row.addView(
                makePill(label, MEDIA_BG, minWidthDp = 38) {
                    if (hapticEnabled) it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    input.consumer(usage)
                },
                pillParams(),
            )
        }

        // 分隔线
        row.addView(
            View(context).apply { setBackgroundColor(Color.parseColor("#40FFFFFF")) },
            LinearLayout.LayoutParams(dp(1), dp(22)).apply { setMargins(dp(6), 0, dp(6), 0) },
        )

        // 自定义快捷键区
        shortcuts.forEach { sc ->
            val pill = makePill(sc.label, SHORTCUT_BG, minWidthDp = 48) {
                if (hapticEnabled) it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                input.combo(sc.modifiers, sc.usage)
            }
            pill.setOnLongClickListener {
                ShortcutEditorDialog.show(
                    context,
                    existing = sc,
                    onSaved = { updated -> render(updated); onShortcutsChanged() },
                    onDeleted = { updated -> render(updated); onShortcutsChanged() },
                )
                true
            }
            row.addView(pill, pillParams())
        }

        // 新增按钮
        row.addView(
            makePill("＋", ADD_BG, minWidthDp = 36) {
                ShortcutEditorDialog.show(
                    context,
                    onSaved = { updated -> render(updated); onShortcutsChanged() },
                )
            },
            pillParams(),
        )
    }

    private fun makePill(label: String, color: Int, minWidthDp: Int, onClick: (View) -> Unit) =
        TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            maxLines = 1
            minWidth = dp(minWidthDp)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            background = GradientDrawable().apply {
                setColor(color)
                cornerRadius = dp(6).toFloat()
            }
            setOnClickListener { onClick(it) }
        }

    private fun pillParams() =
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34)).apply {
            setMargins(dp(3), 0, dp(3), 0)
        }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        private val MEDIA_BG = Color.parseColor("#2A4154")
        private val SHORTCUT_BG = Color.parseColor("#32343A")
        private val ADD_BG = Color.parseColor("#2E5C43")
    }
}
