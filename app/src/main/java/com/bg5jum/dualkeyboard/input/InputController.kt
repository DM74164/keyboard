package com.bg5jum.dualkeyboard.input

import com.bg5jum.dualkeyboard.hid.HidDescriptor
import com.bg5jum.dualkeyboard.hid.HidReports
import com.bg5jum.dualkeyboard.hid.HidTransport
import kotlin.math.roundToInt

/**
 * 把界面操作（按键、修饰键、触控板、宏序列）转换成 HID 报告。与传输方式无关：
 * 经典蓝牙、BLE、电脑接收程序和有线 USB 都通过 [transport] 发送。
 *
 * 修饰键点按循环：关 → 单次（按下一个普通键后自动松开）→ 锁定 → 关。
 * 公开方法线程安全（支持后台宏执行器与主线程界面并发调用）。
 */
class InputController(private val transport: () -> HidTransport?) {

    private val pressed = LinkedHashSet<Int>()
    @Volatile var latched = 0; private set
    @Volatile var locked = 0; private set
    private var buttons = 0
    private var remX = 0f
    private var remY = 0f
    private var remWheel = 0f
    private var remPan = 0f

    /** 修饰键状态变化时回调 (单次, 锁定)，用于刷新按键高亮。 */
    @Volatile var onModifiersChanged: ((Int, Int) -> Unit)? = null

    /** releaseAll 被调用时通知界面复位普通键与鼠标键的按下视觉状态。 */
    @Volatile var onReleasedAll: (() -> Unit)? = null

    val modifiers get() = latched or locked

    // ---------- 键盘 ----------

    @Synchronized
    fun keyDown(usage: Int) {
        pressed.add(usage)
        sendKeyboard()
    }

    @Synchronized
    fun keyUp(usage: Int) {
        if (!pressed.remove(usage)) return
        sendKeyboard()
        if (pressed.isEmpty() && latched != 0) {
            latched = 0
            sendKeyboard()
            onModifiersChanged?.invoke(latched, locked)
        }
    }

    @Synchronized
    fun toggleModifier(bit: Int) {
        when {
            locked and bit != 0 -> locked = locked and bit.inv()
            latched and bit != 0 -> { latched = latched and bit.inv(); locked = locked or bit }
            else -> latched = latched or bit
        }
        sendKeyboard()
        onModifiersChanged?.invoke(latched, locked)
    }

    /** 发送一次组合键（快捷键），例如 Ctrl+C。会叠加当前修饰键，并在触发后清理单次修饰键。 */
    @Synchronized
    fun combo(mods: Int, usage: Int) {
        val keys = if (usage == 0) pressed.toList() else (pressed + usage).toList()
        send(HidDescriptor.ID_KEYBOARD, HidReports.keyboard(modifiers or mods, keys))
        val hadLatched = latched != 0
        if (pressed.isEmpty() && hadLatched) latched = 0
        sendKeyboard()
        if (pressed.isEmpty() && hadLatched) onModifiersChanged?.invoke(latched, locked)
    }

    /**
     * 发送精确组合键（供后台宏序列使用）：
     * 不受当前锁定/单次修饰键干扰，支持单修饰键轻按（usage == 0），且不从后台线程触发 UI 修饰键回调。
     */
    @Synchronized
    fun sendExactCombo(mods: Int, usage: Int) {
        val keys = if (usage == 0) emptyList() else listOf(usage)
        send(HidDescriptor.ID_KEYBOARD, HidReports.keyboard(mods, keys))
        sendKeyboard()
    }

    /** 松开所有按键，断开连接或切换界面时调用，避免电脑端卡键。 */
    @Synchronized
    fun releaseAll() {
        pressed.clear(); latched = 0; locked = 0; buttons = 0
        remX = 0f; remY = 0f; remWheel = 0f; remPan = 0f
        sendKeyboard()
        send(HidDescriptor.ID_MOUSE, HidReports.mouse(0))
        onModifiersChanged?.invoke(latched, locked)
        onReleasedAll?.invoke()
    }

    private fun sendKeyboard() =
        send(HidDescriptor.ID_KEYBOARD, HidReports.keyboard(modifiers, pressed.toList()))

    // ---------- 鼠标 / 触控板 ----------

    /** 相对移动，保留小数余量，慢速移动也不会丢失精度。 */
    @Synchronized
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

    /** 滚动，单位为“格”，可以是小数。vertical 正值向上，horizontal 正值向右。大位移按帧拆分。 */
    @Synchronized
    fun scroll(vertical: Float, horizontal: Float) {
        remWheel += vertical; remPan += horizontal
        var iw = remWheel.roundToInt()
        var ip = remPan.roundToInt()
        if (iw == 0 && ip == 0) return
        remWheel -= iw; remPan -= ip
        while (iw != 0 || ip != 0) {
            val sw = iw.coerceIn(-127, 127); val sp = ip.coerceIn(-127, 127)
            send(HidDescriptor.ID_MOUSE, HidReports.mouse(buttons, wheel = sw, pan = sp))
            iw -= sw; ip -= sp
        }
    }

    @Synchronized
    fun buttonDown(button: Int) {
        buttons = buttons or button
        send(HidDescriptor.ID_MOUSE, HidReports.mouse(buttons))
    }

    @Synchronized
    fun buttonUp(button: Int) {
        buttons = buttons and button.inv()
        send(HidDescriptor.ID_MOUSE, HidReports.mouse(buttons))
    }

    @Synchronized
    fun click(button: Int) { buttonDown(button); buttonUp(button) }

    // ---------- 多媒体 ----------

    @Synchronized
    fun consumer(usage: Int) {
        send(HidDescriptor.ID_CONSUMER, HidReports.consumer(usage))
        send(HidDescriptor.ID_CONSUMER, HidReports.consumer(0))
    }

    private fun send(id: Byte, payload: ByteArray): Boolean = transport()?.send(id, payload) ?: false
}
