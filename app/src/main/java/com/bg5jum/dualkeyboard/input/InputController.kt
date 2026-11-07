package com.bg5jum.dualkeyboard.input

import com.bg5jum.dualkeyboard.hid.HidDescriptor
import com.bg5jum.dualkeyboard.hid.HidReports
import com.bg5jum.dualkeyboard.hid.HidTransport
import kotlin.math.roundToInt

/**
 * 把界面操作（按键、修饰键、触控板）转换成 HID 报告。与传输方式无关：
 * 蓝牙和有线模式都通过 [transport] 发送。
 *
 * 修饰键点按循环：关 → 单次（按下一个普通键后自动松开）→ 锁定 → 关。
 */
class InputController(private val transport: () -> HidTransport?) {

    private val pressed = LinkedHashSet<Int>()
    var latched = 0; private set
    var locked = 0; private set
    private var buttons = 0
    private var remX = 0f
    private var remY = 0f
    private var remWheel = 0f
    private var remPan = 0f

    /** 修饰键状态变化时回调 (单次, 锁定)，用于刷新按键高亮。 */
    var onModifiersChanged: ((Int, Int) -> Unit)? = null

    val modifiers get() = latched or locked

    // ---------- 键盘 ----------

    fun keyDown(usage: Int) {
        pressed.add(usage)
        sendKeyboard()
    }

    fun keyUp(usage: Int) {
        if (!pressed.remove(usage)) return
        sendKeyboard()
        if (pressed.isEmpty() && latched != 0) {
            latched = 0
            sendKeyboard()
            onModifiersChanged?.invoke(latched, locked)
        }
    }

    fun toggleModifier(bit: Int) {
        when {
            locked and bit != 0 -> locked = locked and bit.inv()
            latched and bit != 0 -> { latched = latched and bit.inv(); locked = locked or bit }
            else -> latched = latched or bit
        }
        sendKeyboard()
        onModifiersChanged?.invoke(latched, locked)
    }

    /** 发送一次组合键（快捷键），例如 Ctrl+C。 */
    fun combo(mods: Int, usage: Int) {
        send(HidDescriptor.ID_KEYBOARD, HidReports.keyboard(modifiers or mods, listOf(usage)))
        sendKeyboard()
    }

    /** 松开所有按键，断开连接或切换界面时调用，避免电脑端卡键。 */
    fun releaseAll() {
        pressed.clear(); latched = 0; locked = 0; buttons = 0
        sendKeyboard()
        send(HidDescriptor.ID_MOUSE, HidReports.mouse(0))
        onModifiersChanged?.invoke(latched, locked)
    }

    private fun sendKeyboard() =
        send(HidDescriptor.ID_KEYBOARD, HidReports.keyboard(modifiers, pressed.toList()))

    // ---------- 鼠标 / 触控板 ----------

    /** 相对移动，保留小数余量，慢速移动也不会丢失精度。 */
    fun move(dx: Float, dy: Float) {
        remX += dx; remY += dy
        var ix = remX.toInt(); var iy = remY.toInt()
        remX -= ix; remY -= iy
        while (ix != 0 || iy != 0) {
            val sx = ix.coerceIn(-127, 127); val sy = iy.coerceIn(-127, 127)
            send(HidDescriptor.ID_MOUSE, HidReports.mouse(buttons, sx, sy))
            ix -= sx; iy -= sy
        }
    }

    /** 滚动，单位为“格”，可以是小数。vertical 正值向上，horizontal 正值向右。 */
    fun scroll(vertical: Float, horizontal: Float) {
        remWheel += vertical; remPan += horizontal
        val w = remWheel.roundToInt().coerceIn(-127, 127)
        val p = remPan.roundToInt().coerceIn(-127, 127)
        if (w == 0 && p == 0) return
        remWheel -= w; remPan -= p
        send(HidDescriptor.ID_MOUSE, HidReports.mouse(buttons, wheel = w, pan = p))
    }

    fun buttonDown(button: Int) {
        buttons = buttons or button
        send(HidDescriptor.ID_MOUSE, HidReports.mouse(buttons))
    }

    fun buttonUp(button: Int) {
        buttons = buttons and button.inv()
        send(HidDescriptor.ID_MOUSE, HidReports.mouse(buttons))
    }

    fun click(button: Int) { buttonDown(button); buttonUp(button) }

    // ---------- 多媒体 ----------

    fun consumer(usage: Int) {
        send(HidDescriptor.ID_CONSUMER, HidReports.consumer(usage))
        send(HidDescriptor.ID_CONSUMER, HidReports.consumer(0))
    }

    private fun send(id: Byte, payload: ByteArray): Boolean = transport()?.send(id, payload) ?: false
}
