package com.bg5jum.dualkeyboard.usb

import android.content.Context

/** 是否使用有线（USB）模式。开启时不启动蓝牙。选择会保存。 */
object WiredMode {
    private const val PREFS = "settings"
    private const val KEY = "wired_mode"

    var enabled = false; private set

    fun load(ctx: Context) {
        enabled = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)
    }

    fun set(ctx: Context, on: Boolean) {
        enabled = on
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
    }
}
