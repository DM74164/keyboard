package com.bg5jum.dualkeyboard.net

import android.content.Context

/** 是否使用“电脑接收程序”模式（Wi-Fi / USB adb）。选择会保存，下次启动沿用。 */
object NetMode {
    private const val PREFS = "settings"
    private const val KEY = "net_mode"

    var enabled = false; private set

    fun load(ctx: Context) {
        enabled = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)
    }

    fun set(ctx: Context, on: Boolean) {
        enabled = on
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
    }
}
