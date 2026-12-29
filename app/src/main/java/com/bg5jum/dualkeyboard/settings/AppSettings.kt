package com.bg5jum.dualkeyboard.settings

import android.content.Context

/** 键盘布局模式：标准全键盘 / 横屏自动分体 / 始终分体键盘。 */
enum class KeyboardLayoutMode(val label: String) {
    STANDARD("标准全键盘"),
    AUTO_SPLIT("横屏自动分体"),
    SPLIT("始终分体键盘");

    fun shouldSplit(isLandscape: Boolean, screenWidthDp: Int): Boolean = when (this) {
        STANDARD -> false
        AUTO_SPLIT -> isLandscape && screenWidthDp >= 560
        SPLIT -> true
    }

    companion object {
        fun fromName(name: String?): KeyboardLayoutMode =
            entries.firstOrNull { it.name == name } ?: STANDARD
    }
}

/**
 * 触控板、键盘与界面偏好设置，持久化到 SharedPreferences("settings")。
 */
data class AppSettings(
    val touchpadSensitivity: Float = DEFAULT_SENSITIVITY,
    val scrollSpeed: Float = DEFAULT_SCROLL_SPEED,
    val naturalScroll: Boolean = true,
    val tapToClick: Boolean = true,
    val hapticFeedback: Boolean = true,
    val keepScreenOn: Boolean = true,
    val showToolbar: Boolean = true,
    val keyboardKeyHeightDp: Int = DEFAULT_KEY_HEIGHT_DP,
    val keyboardLayoutMode: KeyboardLayoutMode = KeyboardLayoutMode.STANDARD,
    val viewMode: Int = 0,
) {
    fun clamped(): AppSettings = copy(
        touchpadSensitivity = touchpadSensitivity.coerceIn(MIN_SENSITIVITY, MAX_SENSITIVITY),
        scrollSpeed = scrollSpeed.coerceIn(MIN_SCROLL_SPEED, MAX_SCROLL_SPEED),
        keyboardKeyHeightDp = keyboardKeyHeightDp.coerceIn(MIN_KEY_HEIGHT_DP, MAX_KEY_HEIGHT_DP),
        viewMode = viewMode.coerceIn(0, 2),
    )

    companion object {
        const val MIN_SENSITIVITY = 0.4f
        const val MAX_SENSITIVITY = 2.5f
        const val DEFAULT_SENSITIVITY = 1.0f

        const val MIN_SCROLL_SPEED = 0.4f
        const val MAX_SCROLL_SPEED = 2.5f
        const val DEFAULT_SCROLL_SPEED = 1.0f

        const val MIN_KEY_HEIGHT_DP = 34
        const val MAX_KEY_HEIGHT_DP = 60
        const val DEFAULT_KEY_HEIGHT_DP = 44

        private const val PREFS = "settings"
        private const val KEY_SENSITIVITY = "touchpad_sensitivity"
        private const val KEY_SCROLL_SPEED = "scroll_speed"
        private const val KEY_NATURAL_SCROLL = "natural_scroll"
        private const val KEY_TAP_TO_CLICK = "tap_to_click"
        private const val KEY_HAPTIC = "haptic_feedback"
        private const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
        private const val KEY_SHOW_TOOLBAR = "show_toolbar"
        private const val KEY_KEY_HEIGHT = "keyboard_key_height_dp"
        private const val KEY_LAYOUT_MODE = "keyboard_layout_mode"
        private const val KEY_VIEW_MODE = "view_mode"

        fun load(ctx: Context): AppSettings {
            val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return AppSettings(
                touchpadSensitivity = p.getFloat(KEY_SENSITIVITY, DEFAULT_SENSITIVITY),
                scrollSpeed = p.getFloat(KEY_SCROLL_SPEED, DEFAULT_SCROLL_SPEED),
                naturalScroll = p.getBoolean(KEY_NATURAL_SCROLL, true),
                tapToClick = p.getBoolean(KEY_TAP_TO_CLICK, true),
                hapticFeedback = p.getBoolean(KEY_HAPTIC, true),
                keepScreenOn = p.getBoolean(KEY_KEEP_SCREEN_ON, true),
                showToolbar = p.getBoolean(KEY_SHOW_TOOLBAR, true),
                keyboardKeyHeightDp = p.getInt(KEY_KEY_HEIGHT, DEFAULT_KEY_HEIGHT_DP),
                keyboardLayoutMode = KeyboardLayoutMode.fromName(p.getString(KEY_LAYOUT_MODE, null)),
                viewMode = p.getInt(KEY_VIEW_MODE, 0),
            ).clamped()
        }

        fun save(ctx: Context, s: AppSettings) {
            val c = s.clamped()
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putFloat(KEY_SENSITIVITY, c.touchpadSensitivity)
                .putFloat(KEY_SCROLL_SPEED, c.scrollSpeed)
                .putBoolean(KEY_NATURAL_SCROLL, c.naturalScroll)
                .putBoolean(KEY_TAP_TO_CLICK, c.tapToClick)
                .putBoolean(KEY_HAPTIC, c.hapticFeedback)
                .putBoolean(KEY_KEEP_SCREEN_ON, c.keepScreenOn)
                .putBoolean(KEY_SHOW_TOOLBAR, c.showToolbar)
                .putInt(KEY_KEY_HEIGHT, c.keyboardKeyHeightDp)
                .putString(KEY_LAYOUT_MODE, c.keyboardLayoutMode.name)
                .putInt(KEY_VIEW_MODE, c.viewMode)
                .apply()
        }

        fun saveViewMode(ctx: Context, viewMode: Int) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt(KEY_VIEW_MODE, viewMode.coerceIn(0, 2))
                .apply()
        }
    }
}
