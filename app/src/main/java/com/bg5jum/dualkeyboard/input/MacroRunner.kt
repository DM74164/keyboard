package com.bg5jum.dualkeyboard.input

import com.bg5jum.dualkeyboard.hid.KeyCodes
import com.bg5jum.dualkeyboard.settings.Macro
import com.bg5jum.dualkeyboard.settings.MacroStep
import java.util.concurrent.atomic.AtomicInteger

/**
 * 在后台线程顺序执行多步骤宏序列，支持随时中断（切后台、断连或启动新宏时自动取消前一条）。
 * [sleepFn] 可注入用于单元测试避免真实等待。
 */
class MacroRunner(
    private val input: InputController,
    private val sleepFn: (Long) -> Unit = { Thread.sleep(it) },
) {
    private val generation = AtomicInteger(0)
    @Volatile private var worker: Thread? = null

    fun play(macro: Macro) {
        val gen = generation.incrementAndGet()
        worker?.interrupt()
        val t = Thread({ executeSteps(macro.steps, gen) }, "macro-runner-$gen").apply {
            isDaemon = true
        }
        worker = t
        t.start()
    }

    /** 同步执行（主要供单元测试直接校验步骤序列）。 */
    fun playBlocking(macro: Macro) {
        val gen = generation.incrementAndGet()
        executeSteps(macro.steps, gen)
    }

    fun cancel() {
        generation.incrementAndGet()
        worker?.interrupt()
        worker = null
    }

    private fun executeSteps(steps: List<MacroStep>, gen: Int) {
        try {
            for (step in steps) {
                if (gen != generation.get() || Thread.currentThread().isInterrupted) return
                when (step) {
                    is MacroStep.Combo -> {
                        input.sendExactCombo(step.modifiers, step.usage)
                        sleepFn(COMBO_PACE_MS)
                    }
                    is MacroStep.TypeText -> {
                        for (ch in step.text) {
                            if (gen != generation.get() || Thread.currentThread().isInterrupted) return
                            val mapped = KeyCodes.fromAscii(ch) ?: continue
                            input.sendExactCombo(mapped.first, mapped.second)
                            sleepFn(CHAR_PACE_MS)
                        }
                    }
                    is MacroStep.Delay -> {
                        sleepFn(step.ms.toLong())
                    }
                    is MacroStep.Media -> {
                        input.consumer(step.usage)
                        sleepFn(COMBO_PACE_MS)
                    }
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    companion object {
        const val CHAR_PACE_MS = 20L
        const val COMBO_PACE_MS = 30L
    }
}
