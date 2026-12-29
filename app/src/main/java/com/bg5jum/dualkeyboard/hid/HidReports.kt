package com.bg5jum.dualkeyboard.hid

/** 修饰键位（键盘报告第 0 字节）。 */
object Modifier {
    const val LEFT_CTRL = 0x01
    const val LEFT_SHIFT = 0x02
    const val LEFT_ALT = 0x04
    const val LEFT_GUI = 0x08 // Win / Command
    const val RIGHT_CTRL = 0x10
    const val RIGHT_SHIFT = 0x20
    const val RIGHT_ALT = 0x40
    const val RIGHT_GUI = 0x80
}

/** 鼠标按键位。 */
object MouseButton {
    const val LEFT = 0x01
    const val RIGHT = 0x02
    const val MIDDLE = 0x04
    const val BACK = 0x08
    const val FORWARD = 0x10
}

/** 生成各类报告的负载（不含 Report ID，由传输层附加）。 */
object HidReports {

    /** 键盘报告：最多 6 个同时按下的键，多余的忽略。 */
    fun keyboard(modifiers: Int, keys: List<Int>): ByteArray {
        val r = ByteArray(HidDescriptor.KEYBOARD_LEN)
        r[0] = modifiers.toByte()
        keys.take(6).forEachIndexed { i, k -> r[2 + i] = k.toByte() }
        return r
    }

    /** 鼠标报告：位移会被限制在 -127..127，大位移需要调用方拆成多帧。 */
    fun mouse(buttons: Int, dx: Int = 0, dy: Int = 0, wheel: Int = 0, pan: Int = 0): ByteArray =
        byteArrayOf(
            (buttons and 0x1F).toByte(),
            clamp(dx), clamp(dy), clamp(wheel), clamp(pan),
        )

    /** 多媒体键报告，usage 为 0 表示松开。 */
    fun consumer(usage: Int): ByteArray =
        byteArrayOf((usage and 0xFF).toByte(), ((usage shr 8) and 0xFF).toByte())

    private fun clamp(v: Int): Byte = v.coerceIn(-127, 127).toByte()
}

/** 常用多媒体键 usage。 */
object ConsumerUsage {
    const val PLAY_PAUSE = 0x00CD
    const val NEXT = 0x00B5
    const val PREV = 0x00B6
    const val STOP = 0x00B7
    const val MUTE = 0x00E2
    const val VOL_UP = 0x00E9
    const val VOL_DOWN = 0x00EA
}
