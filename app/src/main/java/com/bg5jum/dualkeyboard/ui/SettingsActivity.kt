package com.bg5jum.dualkeyboard.ui

import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.bg5jum.dualkeyboard.R
import com.bg5jum.dualkeyboard.settings.AppSettings
import com.bg5jum.dualkeyboard.settings.Shortcut
import com.bg5jum.dualkeyboard.settings.ShortcutStore
import kotlin.math.roundToInt

/** 触控板、键盘布局与自定义快捷键设置页。 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var settings: AppSettings
    private lateinit var shortcutListContainer: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        applyInsets()

        settings = AppSettings.load(this)
        shortcutListContainer = findViewById(R.id.shortcutList)

        bindTouchpadControls()
        bindKeyboardControls()
        bindShortcutControls()
        renderShortcuts(ShortcutStore.load(this))
    }

    private fun bindTouchpadControls() {
        val sensValue = findViewById<TextView>(R.id.sensitivityValue)
        val sensSeek = findViewById<SeekBar>(R.id.sensitivitySeek)
        // 0.4 .. 2.5，步进 0.1 -> progress 0..21
        sensSeek.max = ((AppSettings.MAX_SENSITIVITY - AppSettings.MIN_SENSITIVITY) * 10).roundToInt()
        sensSeek.progress = ((settings.touchpadSensitivity - AppSettings.MIN_SENSITIVITY) * 10).roundToInt()
        sensValue.text = "%.1fx".format(settings.touchpadSensitivity)
        sensSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val v = AppSettings.MIN_SENSITIVITY + progress / 10f
                sensValue.text = "%.1fx".format(v)
                if (fromUser) updateSettings { copy(touchpadSensitivity = v) }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        val scrollValue = findViewById<TextView>(R.id.scrollSpeedValue)
        val scrollSeek = findViewById<SeekBar>(R.id.scrollSpeedSeek)
        scrollSeek.max = ((AppSettings.MAX_SCROLL_SPEED - AppSettings.MIN_SCROLL_SPEED) * 10).roundToInt()
        scrollSeek.progress = ((settings.scrollSpeed - AppSettings.MIN_SCROLL_SPEED) * 10).roundToInt()
        scrollValue.text = "%.1fx".format(settings.scrollSpeed)
        scrollSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val v = AppSettings.MIN_SCROLL_SPEED + progress / 10f
                scrollValue.text = "%.1fx".format(v)
                if (fromUser) updateSettings { copy(scrollSpeed = v) }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        findViewById<SwitchCompat>(R.id.naturalScrollSwitch).apply {
            isChecked = settings.naturalScroll
            setOnCheckedChangeListener { _, checked -> updateSettings { copy(naturalScroll = checked) } }
        }
        findViewById<SwitchCompat>(R.id.tapToClickSwitch).apply {
            isChecked = settings.tapToClick
            setOnCheckedChangeListener { _, checked -> updateSettings { copy(tapToClick = checked) } }
        }
    }

    private fun bindKeyboardControls() {
        val heightValue = findViewById<TextView>(R.id.keyHeightValue)
        val heightSeek = findViewById<SeekBar>(R.id.keyHeightSeek)
        heightSeek.max = AppSettings.MAX_KEY_HEIGHT_DP - AppSettings.MIN_KEY_HEIGHT_DP
        heightSeek.progress = settings.keyboardKeyHeightDp - AppSettings.MIN_KEY_HEIGHT_DP
        heightValue.text = "${settings.keyboardKeyHeightDp} dp"
        heightSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val dp = AppSettings.MIN_KEY_HEIGHT_DP + progress
                heightValue.text = "$dp dp"
                if (fromUser) updateSettings { copy(keyboardKeyHeightDp = dp) }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        findViewById<SwitchCompat>(R.id.showToolbarSwitch).apply {
            isChecked = settings.showToolbar
            setOnCheckedChangeListener { _, checked -> updateSettings { copy(showToolbar = checked) } }
        }
        findViewById<SwitchCompat>(R.id.hapticSwitch).apply {
            isChecked = settings.hapticFeedback
            setOnCheckedChangeListener { _, checked -> updateSettings { copy(hapticFeedback = checked) } }
        }
        findViewById<SwitchCompat>(R.id.keepScreenOnSwitch).apply {
            isChecked = settings.keepScreenOn
            setOnCheckedChangeListener { _, checked -> updateSettings { copy(keepScreenOn = checked) } }
        }
    }

    private fun bindShortcutControls() {
        findViewById<Button>(R.id.addShortcutBtn).setOnClickListener {
            ShortcutEditorDialog.show(this, onSaved = { renderShortcuts(it) })
        }
        findViewById<Button>(R.id.resetShortcutsBtn).setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("恢复默认快捷键？")
                .setMessage("这将覆盖当前自定义快捷键列表。")
                .setPositiveButton("恢复") { _, _ ->
                    renderShortcuts(ShortcutStore.resetDefaults(this))
                    Toast.makeText(this, "已恢复默认快捷键", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("取消", null)
                .show()
        }
    }

    private fun renderShortcuts(list: List<Shortcut>) {
        shortcutListContainer.removeAllViews()
        if (list.isEmpty()) {
            shortcutListContainer.addView(
                TextView(this).apply {
                    text = "暂无快捷键，点下方“新增快捷键”添加。"
                    setPadding(0, dp(8), 0, dp(8))
                },
            )
            return
        }
        list.forEach { sc ->
            val row = Button(this, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
                isAllCaps = false
                textAlignment = android.view.View.TEXT_ALIGNMENT_VIEW_START
                text = "${sc.label}   (${ShortcutStore.formatCombo(sc.modifiers, sc.usage)})"
                setOnClickListener {
                    ShortcutEditorDialog.show(
                        this@SettingsActivity,
                        existing = sc,
                        onSaved = { renderShortcuts(it) },
                        onDeleted = { renderShortcuts(it) },
                    )
                }
            }
            shortcutListContainer.addView(
                row,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
            )
        }
    }

    private fun updateSettings(transform: AppSettings.() -> AppSettings) {
        settings = settings.transform().clamped()
        AppSettings.save(this, settings)
    }

    private fun applyInsets() {
        val root = findViewById<android.view.View>(R.id.root)
        val pad = root.paddingLeft
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(pad + bars.left, pad + bars.top, pad + bars.right, pad + bars.bottom)
            insets
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
