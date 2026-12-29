package com.bg5jum.dualkeyboard.hid

/**
 * HID 报告描述符：蓝牙（经典/BLE）、电脑接收程序和 USB 有线模式使用相同的集合定义。
 *
 * Report ID 1 = 键盘（8 字节：修饰键、保留、6 个键码）
 * Report ID 2 = 鼠标/触控板（5 字节：按键、X、Y、滚轮、水平滚动）
 * Report ID 3 = 多媒体键（2 字节：Consumer usage）
 *
 * 使用标准 Boot 风格的格式，Windows / macOS / Linux 都无需额外驱动。
 */
object HidDescriptor {
    const val ID_KEYBOARD: Byte = 1
    const val ID_MOUSE: Byte = 2
    const val ID_CONSUMER: Byte = 3

    const val KEYBOARD_LEN = 8
    const val MOUSE_LEN = 5
    const val CONSUMER_LEN = 2

    /** 键盘集合（不含 Report ID）。 */
    private val KEYBOARD_BODY: IntArray = intArrayOf(
        // ---- 键盘 ----
        0x05, 0x01,       // Usage Page (Generic Desktop)
        0x09, 0x06,       // Usage (Keyboard)
        0xA1, 0x01,       // Collection (Application)
        0x05, 0x07,       //   Usage Page (Key Codes)
        0x19, 0xE0,       //   Usage Minimum (Left Ctrl)
        0x29, 0xE7,       //   Usage Maximum (Right GUI)
        0x15, 0x00,       //   Logical Minimum (0)
        0x25, 0x01,       //   Logical Maximum (1)
        0x75, 0x01,       //   Report Size (1)
        0x95, 0x08,       //   Report Count (8)
        0x81, 0x02,       //   Input (Data, Var, Abs) -- 修饰键
        0x95, 0x01,       //   Report Count (1)
        0x75, 0x08,       //   Report Size (8)
        0x81, 0x01,       //   Input (Const) -- 保留字节
        0x95, 0x05,       //   Report Count (5)
        0x75, 0x01,       //   Report Size (1)
        0x05, 0x08,       //   Usage Page (LEDs)
        0x19, 0x01,       //   Usage Minimum (Num Lock)
        0x29, 0x05,       //   Usage Maximum (Kana)
        0x91, 0x02,       //   Output (Data, Var, Abs) -- LED
        0x95, 0x01,       //   Report Count (1)
        0x75, 0x03,       //   Report Size (3)
        0x91, 0x01,       //   Output (Const) -- LED 填充
        0x95, 0x06,       //   Report Count (6)
        0x75, 0x08,       //   Report Size (8)
        0x15, 0x00,       //   Logical Minimum (0)
        0x25, 0x65,       //   Logical Maximum (101)
        0x05, 0x07,       //   Usage Page (Key Codes)
        0x19, 0x00,       //   Usage Minimum (0)
        0x29, 0x65,       //   Usage Maximum (101)
        0x81, 0x00,       //   Input (Data, Array) -- 6 个按键
        0xC0,             // End Collection
    )

    /** 鼠标集合（不含 Report ID）。 */
    private val MOUSE_BODY: IntArray = intArrayOf(
        // ---- 鼠标 / 触控板 ----
        0x05, 0x01,       // Usage Page (Generic Desktop)
        0x09, 0x02,       // Usage (Mouse)
        0xA1, 0x01,       // Collection (Application)
        0x09, 0x01,       //   Usage (Pointer)
        0xA1, 0x00,       //   Collection (Physical)
        0x05, 0x09,       //     Usage Page (Buttons)
        0x19, 0x01,       //     Usage Minimum (1)
        0x29, 0x05,       //     Usage Maximum (5)
        0x15, 0x00,       //     Logical Minimum (0)
        0x25, 0x01,       //     Logical Maximum (1)
        0x95, 0x05,       //     Report Count (5)
        0x75, 0x01,       //     Report Size (1)
        0x81, 0x02,       //     Input (Data, Var, Abs) -- 5 个按键
        0x95, 0x01,       //     Report Count (1)
        0x75, 0x03,       //     Report Size (3)
        0x81, 0x01,       //     Input (Const) -- 填充
        0x05, 0x01,       //     Usage Page (Generic Desktop)
        0x09, 0x30,       //     Usage (X)
        0x09, 0x31,       //     Usage (Y)
        0x09, 0x38,       //     Usage (Wheel)
        0x15, 0x81,       //     Logical Minimum (-127)
        0x25, 0x7F,       //     Logical Maximum (127)
        0x75, 0x08,       //     Report Size (8)
        0x95, 0x03,       //     Report Count (3)
        0x81, 0x06,       //     Input (Data, Var, Rel)
        0x05, 0x0C,       //     Usage Page (Consumer)
        0x0A, 0x38, 0x02, //     Usage (AC Pan) -- 水平滚动
        0x95, 0x01,       //     Report Count (1)
        0x81, 0x06,       //     Input (Data, Var, Rel)
        0xC0,             //   End Collection
        0xC0,             // End Collection
    )

    /** 多媒体键集合（不含 Report ID）。 */
    private val CONSUMER_BODY: IntArray = intArrayOf(
        // ---- 多媒体键 ----
        0x05, 0x0C,       // Usage Page (Consumer)
        0x09, 0x01,       // Usage (Consumer Control)
        0xA1, 0x01,       // Collection (Application)
        0x15, 0x00,       //   Logical Minimum (0)
        0x26, 0xFF, 0x03, //   Logical Maximum (1023)
        0x19, 0x00,       //   Usage Minimum (0)
        0x2A, 0xFF, 0x03, //   Usage Maximum (1023)
        0x75, 0x10,       //   Report Size (16)
        0x95, 0x01,       //   Report Count (1)
        0x81, 0x00,       //   Input (Data, Array)
        0xC0,             // End Collection
    )

    /** 在 Collection(Application) 之后插入 Report ID。 */
    private fun withId(body: IntArray, id: Byte): IntArray {
        val at = 6 // Usage Page(2) + Usage(2) + Collection(2)
        return body.copyOfRange(0, at) + intArrayOf(0x85, id.toInt()) + body.copyOfRange(at, body.size)
    }

    private fun IntArray.bytes() = ByteArray(size) { this[it].toByte() }

    /** 蓝牙（经典/BLE）用：三个集合合并，用 Report ID 区分。 */
    val DESCRIPTOR: ByteArray =
        (withId(KEYBOARD_BODY, ID_KEYBOARD) + withId(MOUSE_BODY, ID_MOUSE) + withId(CONSUMER_BODY, ID_CONSUMER)).bytes()

    /** USB 有线用：每个集合单独一个 HID 接口（/dev/hidgN），不带 Report ID。 */
    val USB_KEYBOARD: ByteArray = KEYBOARD_BODY.bytes()
    val USB_MOUSE: ByteArray = MOUSE_BODY.bytes()
    val USB_CONSUMER: ByteArray = CONSUMER_BODY.bytes()
}
