package com.bg5jum.dualkeyboard.settings

import android.content.Context
import com.bg5jum.dualkeyboard.hid.ConsumerUsage
import com.bg5jum.dualkeyboard.hid.KeyCodes as K
import com.bg5jum.dualkeyboard.hid.Modifier as M
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** 宏序列中的单个动作。 */
sealed class MacroStep {
    data class Combo(val modifiers: Int, val usage: Int) : MacroStep()
    data class TypeText(val text: String) : MacroStep()
    data class Delay(val ms: Int) : MacroStep()
    data class Media(val usage: Int) : MacroStep()
}

/** 一条可由多步动作组成的自定义宏。 */
data class Macro(
    val id: String,
    val label: String,
    val steps: List<MacroStep>,
)

/**
 * 宏脚本解析、格式化与持久化。
 *
 * 每行一条指令（忽略空行与 # 注释）：
 *   - `key Ctrl+Shift+Esc`（或直接写 `Ctrl+C`、`Win+R`、`Enter`）
 *   - `text hello world`（输入 US 布局可见 ASCII 文本）
 *   - `wait 300`（等待 10..5000 毫秒）
 *   - `media play|next|prev|stop|mute|vol+|vol-`
 */
object MacroStore {
    const val MIN_DELAY_MS = 10
    const val MAX_DELAY_MS = 5000
    const val MAX_STEPS = 64

    private const val PREFS = "settings"
    private const val KEY_MACROS = "custom_macros_v1"

    private val keyByName: Map<String, Int> = buildMap {
        ShortcutStore.keyCatalog.forEach { put(it.name.lowercase(), it.usage) }
        put("return", K.ENTER)
        put("escape", K.ESC)
        put("bs", K.BACKSPACE)
        put("del", K.DELETE)
        put("ins", K.INSERT)
        put("pgup", K.PAGE_UP)
        put("pgdn", K.PAGE_DOWN)
        put("prtsc", K.PRINT_SCREEN)
        put("up", K.UP)
        put("down", K.DOWN)
        put("left", K.LEFT)
        put("right", K.RIGHT)
        put("spc", K.SPACE)
        put("caps", K.CAPS_LOCK)
        put("plus", K.EQUAL)
        put("+", K.EQUAL)
    }

    private val mediaByName: Map<String, Int> = mapOf(
        "play" to ConsumerUsage.PLAY_PAUSE,
        "pause" to ConsumerUsage.PLAY_PAUSE,
        "playpause" to ConsumerUsage.PLAY_PAUSE,
        "next" to ConsumerUsage.NEXT,
        "prev" to ConsumerUsage.PREV,
        "stop" to ConsumerUsage.STOP,
        "mute" to ConsumerUsage.MUTE,
        "vol+" to ConsumerUsage.VOL_UP,
        "volup" to ConsumerUsage.VOL_UP,
        "vol-" to ConsumerUsage.VOL_DOWN,
        "voldown" to ConsumerUsage.VOL_DOWN,
    )

    private val mediaNameByUsage: Map<Int, String> = mapOf(
        ConsumerUsage.PLAY_PAUSE to "play",
        ConsumerUsage.NEXT to "next",
        ConsumerUsage.PREV to "prev",
        ConsumerUsage.STOP to "stop",
        ConsumerUsage.MUTE to "mute",
        ConsumerUsage.VOL_UP to "vol+",
        ConsumerUsage.VOL_DOWN to "vol-",
    )

    fun defaults(): List<Macro> = listOf(
        Macro(
            "macro_terminal",
            "终端",
            listOf(
                MacroStep.Combo(M.LEFT_GUI, K.letter('r')),
                MacroStep.Delay(350),
                MacroStep.TypeText("wt"),
                MacroStep.Combo(0, K.ENTER),
            ),
        ),
        Macro(
            "macro_dup_line",
            "复制行",
            listOf(
                MacroStep.Combo(0, K.HOME),
                MacroStep.Combo(M.LEFT_SHIFT, K.END),
                MacroStep.Combo(M.LEFT_CTRL, K.letter('c')),
                MacroStep.Delay(60),
                MacroStep.Combo(0, K.END),
                MacroStep.Combo(0, K.ENTER),
                MacroStep.Combo(M.LEFT_CTRL, K.letter('v')),
            ),
        ),
        Macro(
            "macro_lock",
            "锁屏",
            listOf(MacroStep.Combo(M.LEFT_GUI, K.letter('l'))),
        ),
    )

    data class ParseResult(val steps: List<MacroStep>, val error: String? = null)

    fun parseScript(script: String): ParseResult {
        val steps = mutableListOf<MacroStep>()
        script.lines().forEachIndexed { idx, raw ->
            val noCr = raw.trimEnd('\r')
            val trimmedStart = noCr.trimStart()
            if (trimmedStart.isEmpty() || trimmedStart.startsWith("#")) return@forEachIndexed
            if (steps.size >= MAX_STEPS) {
                return ParseResult(emptyList(), "第 ${idx + 1} 行：宏步骤不能超过 $MAX_STEPS 条")
            }
            val space = trimmedStart.indexOf(' ')
            val cmd = (if (space < 0) trimmedStart else trimmedStart.substring(0, space)).lowercase()
            val rawArg = if (space < 0) "" else trimmedStart.substring(space + 1)

            when (cmd) {
                "text" -> {
                    // 保留 text 末尾空格（例如 `text sudo `），同时校验均为可映射的 ASCII 字符
                    if (rawArg.isEmpty()) return ParseResult(emptyList(), "第 ${idx + 1} 行：text 后缺少输入内容")
                    val badChar = rawArg.firstOrNull { K.fromAscii(it) == null }
                    if (badChar != null) {
                        return ParseResult(emptyList(), "第 ${idx + 1} 行：text 含不支持的字符 \"$badChar\"（仅支持英文、数字和常见 ASCII 符号）")
                    }
                    steps += MacroStep.TypeText(rawArg)
                }
                "wait", "delay", "sleep" -> {
                    val ms = rawArg.trim().toIntOrNull()
                        ?: return ParseResult(emptyList(), "第 ${idx + 1} 行：wait 需填写毫秒数字")
                    steps += MacroStep.Delay(ms.coerceIn(MIN_DELAY_MS, MAX_DELAY_MS))
                }
                "media" -> {
                    val u = mediaByName[rawArg.trim().lowercase()]
                        ?: return ParseResult(emptyList(), "第 ${idx + 1} 行：不支持的多媒体键 \"${rawArg.trim()}\"")
                    steps += MacroStep.Media(u)
                }
                "key", "combo" -> {
                    val combo = parseCombo(rawArg.trim())
                        ?: return ParseResult(emptyList(), "第 ${idx + 1} 行：无法解析组合键 \"${rawArg.trim()}\"")
                    steps += combo
                }
                else -> {
                    // 省略 key 前缀，直接写 Ctrl+C / Win / Enter 等
                    val line = trimmedStart.trimEnd()
                    val combo = parseCombo(line)
                        ?: return ParseResult(emptyList(), "第 ${idx + 1} 行：无法识别指令 \"$line\"")
                    steps += combo
                }
            }
        }
        if (steps.isEmpty()) return ParseResult(emptyList(), "宏内容为空，请至少添加一步动作")
        return ParseResult(steps)
    }

    fun parseCombo(spec: String): MacroStep.Combo? {
        if (spec.isBlank()) return null
        // 支持把 '+' 本身写成最后一个 token（例如 Ctrl++）
        val tokens = splitComboTokens(spec)
        if (tokens.isEmpty()) return null
        var mods = 0
        var usage: Int? = null
        tokens.forEachIndexed { idx, rawTok ->
            val t = rawTok.trim().lowercase()
            if (t.isEmpty()) return null
            val isLast = idx == tokens.lastIndex
            val modBit = when (t) {
                "ctrl", "control", "lctrl" -> M.LEFT_CTRL
                "rctrl" -> M.RIGHT_CTRL
                "shift", "lshift" -> M.LEFT_SHIFT
                "rshift" -> M.RIGHT_SHIFT
                "alt", "option", "opt", "lalt" -> M.LEFT_ALT
                "ralt" -> M.RIGHT_ALT
                "win", "cmd", "command", "meta", "super", "gui", "win⌘", "lgui" -> M.LEFT_GUI
                "rgui" -> M.RIGHT_GUI
                else -> 0
            }
            if (modBit != 0 && !isLast) {
                mods = mods or modBit
            } else if (isLast) {
                if (modBit != 0) {
                    // 支持单独轻按修饰键（如 `key Win` 打开开始菜单）
                    mods = mods or modBit
                    usage = 0
                } else {
                    usage = keyByName[t] ?: parseHexUsage(t)
                    if (usage == null) return null
                }
            } else {
                return null
            }
        }
        val u = usage ?: return null
        if (mods == 0 && u == 0) return null
        return MacroStep.Combo(mods, u)
    }

    private fun splitComboTokens(spec: String): List<String> {
        val trimmed = spec.trim()
        if (trimmed == "+") return listOf("=") // 容错
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        for (ch in trimmed) {
            if (ch == '+' && cur.isNotEmpty()) {
                out += cur.toString()
                cur.setLength(0)
            } else {
                cur.append(ch)
            }
        }
        if (cur.isNotEmpty()) out += cur.toString()
        return out
    }

    private fun parseHexUsage(t: String): Int? {
        if (!t.startsWith("0x")) return null
        val v = t.removePrefix("0x").toIntOrNull(16) ?: return null
        return if (v in 1..0x65) v else null
    }

    fun formatScript(steps: List<MacroStep>): String = steps.joinToString("\n") { step ->
        when (step) {
            is MacroStep.Combo -> "key ${ShortcutStore.formatCombo(step.modifiers, step.usage)}"
            is MacroStep.TypeText -> "text ${step.text}"
            is MacroStep.Delay -> "wait ${step.ms}"
            is MacroStep.Media -> "media ${mediaNameByUsage[step.usage] ?: "play"}"
        }
    }

    fun summarize(macro: Macro): String = "${macro.steps.size} 步 · ${
        macro.steps.take(3).joinToString(" → ") { step ->
            when (step) {
                is MacroStep.Combo -> ShortcutStore.formatCombo(step.modifiers, step.usage)
                is MacroStep.TypeText -> "\"${step.text.take(10)}\""
                is MacroStep.Delay -> "${step.ms}ms"
                is MacroStep.Media -> mediaNameByUsage[step.usage] ?: "media"
            }
        }
    }${if (macro.steps.size > 3) " …" else ""}"

    fun load(ctx: Context): List<Macro> {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_MACROS, null)
            ?: return defaults()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val label = o.optString("label").trim()
                val script = o.optString("script")
                val parsed = parseScript(script)
                if (label.isEmpty() || parsed.error != null) return@mapNotNull null
                val id = o.optString("id").ifBlank { UUID.randomUUID().toString() }
                Macro(id, label, parsed.steps)
            }
        }.getOrNull() ?: defaults()
    }

    fun saveAll(ctx: Context, list: List<Macro>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(
                JSONObject()
                    .put("id", it.id)
                    .put("label", it.label)
                    .put("script", formatScript(it.steps)),
            )
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_MACROS, arr.toString())
            .apply()
    }

    fun upsert(ctx: Context, macro: Macro): List<Macro> {
        val cur = load(ctx).toMutableList()
        val idx = cur.indexOfFirst { it.id == macro.id }
        if (idx >= 0) cur[idx] = macro else cur += macro
        saveAll(ctx, cur)
        return cur
    }

    fun remove(ctx: Context, id: String): List<Macro> {
        val next = load(ctx).filterNot { it.id == id }
        saveAll(ctx, next)
        return next
    }

    fun resetDefaults(ctx: Context): List<Macro> {
        val defs = defaults()
        saveAll(ctx, defs)
        return defs
    }
}
