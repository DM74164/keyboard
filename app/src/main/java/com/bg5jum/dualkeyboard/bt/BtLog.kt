package com.bg5jum.dualkeyboard.bt

import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 蓝牙事件日志（内存环形缓冲），在“检测”页可查看和复制，便于排查断连。 */
object BtLog {
    private const val MAX = 400
    private val lines = ArrayDeque<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    @Synchronized fun i(msg: String) {
        Log.i("BtHid", msg)
        lines.addLast("${fmt.format(Date())} $msg")
        while (lines.size > MAX) lines.removeFirst()
    }

    @Synchronized fun dump(): String = if (lines.isEmpty()) "（暂无日志）" else lines.joinToString("\n")
}
