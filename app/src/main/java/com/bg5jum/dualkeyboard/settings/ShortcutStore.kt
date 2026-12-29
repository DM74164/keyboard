package com.bg5jum.dualkeyboard.settings

import android.content.Context
import com.bg5jum.dualkeyboard.hid.KeyCodes as K
import com.bg5jum.dualkeyboard.hid.Modifier as M
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** 一条自定义快捷键：支持修饰键位掩码 + 单个 HID 主键码。 */
data class Shortcut(
    val id: String,
    val label: String,
    val modifiers: Int,
    val usage: Int,
)

/** 供可视化编辑器选择的主键条目。 */
data class KeyOption(val name: String, val usage: Int)

/**
 * 快捷键存储与格式化工具。纯编解码函数不依赖 Context，便于 JVM 单元测试。
 */
object ShortcutStore {
    private const val PREFS = "settings"
    private const val KEY_SHORTCUTS = "custom_shortcuts_v1"

    val keyCatalog: List<KeyOption> = buildList {
        ('A'..'Z').forEach { add(KeyOption(it.toString(), K.letter(it))) }
        ('0'..'9').forEach { add(KeyOption(it.toString(), K.digit(it))) }
        (1..12).forEach { add(KeyOption("F$it", K.f(it))) }
        addAll(
            listOf(
                KeyOption("Esc", K.ESC),
                KeyOption("Tab", K.TAB),
                KeyOption("Enter", K.ENTER),
                KeyOption("Space", K.SPACE),
                KeyOption("Backspace", K.BACKSPACE),
                KeyOption("Delete", K.DELETE),
                KeyOption("Insert", K.INSERT),
                KeyOption("Home", K.HOME),
                KeyOption("End", K.END),
                KeyOption("PageUp", K.PAGE_UP),
                KeyOption("PageDown", K.PAGE_DOWN),
                KeyOption("PrintScreen", K.PRINT_SCREEN),
                KeyOption("↑", K.UP),
                KeyOption("↓", K.DOWN),
                KeyOption("←", K.LEFT),
                KeyOption("→", K.RIGHT),
                KeyOption("-", K.MINUS),
                KeyOption("=", K.EQUAL),
                KeyOption("[", K.LEFT_BRACKET),
                KeyOption("]", K.RIGHT_BRACKET),
                KeyOption("\\", K.BACKSLASH),
                KeyOption(";", K.SEMICOLON),
                KeyOption("'", K.QUOTE),
                KeyOption("`", K.GRAVE),
                KeyOption(",", K.COMMA),
                KeyOption(".", K.PERIOD),
                KeyOption("/", K.SLASH),
            ),
        )
    }

    private val usageNames: Map<Int, String> = keyCatalog.associate { it.usage to it.name }

    fun defaults(): List<Shortcut> = listOf(
        Shortcut("builtin_copy", "复制", M.LEFT_CTRL, K.letter('c')),
        Shortcut("builtin_paste", "粘贴", M.LEFT_CTRL, K.letter('v')),
        Shortcut("builtin_cut", "剪切", M.LEFT_CTRL, K.letter('x')),
        Shortcut("builtin_undo", "撤销", M.LEFT_CTRL, K.letter('z')),
        Shortcut("builtin_all", "全选", M.LEFT_CTRL, K.letter('a')),
        Shortcut("builtin_alttab", "切窗口", M.LEFT_ALT, K.TAB),
        Shortcut("builtin_desktop", "桌面", M.LEFT_GUI, K.letter('d')),
        Shortcut("builtin_taskmgr", "任务管理", M.LEFT_CTRL or M.LEFT_SHIFT, K.ESC),
        Shortcut("builtin_snip", "截图", M.LEFT_GUI or M.LEFT_SHIFT, K.letter('s')),
    )

    fun formatCombo(modifiers: Int, usage: Int): String {
        val parts = mutableListOf<String>()
        if (modifiers and (M.LEFT_CTRL or M.RIGHT_CTRL) != 0) parts += "Ctrl"
        if (modifiers and (M.LEFT_SHIFT or M.RIGHT_SHIFT) != 0) parts += "Shift"
        if (modifiers and (M.LEFT_ALT or M.RIGHT_ALT) != 0) parts += "Alt"
        if (modifiers and (M.LEFT_GUI or M.RIGHT_GUI) != 0) parts += "Win⌘"
        if (usage != 0 || parts.isEmpty()) {
            parts += usageNames[usage] ?: "0x%02X".format(usage)
        }
        return parts.joinToString("+")
    }

    fun encode(list: List<Shortcut>): String {
        val arr = JSONArray()
        list.forEach {
            arr.put(
                JSONObject()
                    .put("id", it.id)
                    .put("label", it.label)
                    .put("mods", it.modifiers)
                    .put("usage", it.usage),
            )
        }
        return arr.toString()
    }

    /** 解析 JSON 字符串；若 json 为 null 或格式异常返回 null。 */
    fun decode(json: String?): List<Shortcut>? {
        if (json == null) return null
        return runCatching {
            val arr = JSONArray(json)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val label = o.optString("label").trim()
                val usage = o.optInt("usage", 0)
                if (label.isEmpty() || usage <= 0) return@mapNotNull null
                val id = o.optString("id").ifBlank { UUID.randomUUID().toString() }
                Shortcut(id, label, o.optInt("mods", 0) and 0xFF, usage and 0xFF)
            }
        }.getOrNull()
    }

    fun load(ctx: Context): List<Shortcut> {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_SHORTCUTS, null)
        return decode(raw) ?: defaults()
    }

    fun saveAll(ctx: Context, list: List<Shortcut>) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_SHORTCUTS, encode(list))
            .apply()
    }

    fun upsert(ctx: Context, shortcut: Shortcut): List<Shortcut> {
        val cur = load(ctx).toMutableList()
        val idx = cur.indexOfFirst { it.id == shortcut.id }
        if (idx >= 0) cur[idx] = shortcut else cur += shortcut
        saveAll(ctx, cur)
        return cur
    }

    fun remove(ctx: Context, id: String): List<Shortcut> {
        val next = load(ctx).filterNot { it.id == id }
        saveAll(ctx, next)
        return next
    }

    fun resetDefaults(ctx: Context): List<Shortcut> {
        val defs = defaults()
        saveAll(ctx, defs)
        return defs
    }
}
