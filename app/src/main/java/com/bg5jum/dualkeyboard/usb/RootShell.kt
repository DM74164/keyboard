package com.bg5jum.dualkeyboard.usb

import java.util.concurrent.TimeUnit

/** 以 root 执行 shell 脚本（通过 stdin 传入，避免引号转义问题）。 */
object RootShell {
    data class Result(val code: Int, val out: String)

    fun run(script: String, timeoutSec: Long = 20): Result = try {
        val p = ProcessBuilder("su").redirectErrorStream(true).start()
        p.outputStream.bufferedWriter().use { it.write(script); it.write("\nexit\n") }
        val out = StringBuilder()
        val reader = Thread { out.append(p.inputStream.bufferedReader().readText()) }.apply { start() }
        if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) { p.destroy(); Result(-1, "超时") }
        else { reader.join(1000); Result(p.exitValue(), out.toString()) }
    } catch (e: Exception) {
        Result(-2, "无法执行 su：${e.message}")
    }
}
