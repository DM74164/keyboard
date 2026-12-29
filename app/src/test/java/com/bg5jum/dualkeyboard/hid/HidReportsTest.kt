package com.bg5jum.dualkeyboard.hid

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class HidReportsTest {
    @Test fun keyboardReportLayout() {
        val r = HidReports.keyboard(Modifier.LEFT_CTRL or Modifier.LEFT_SHIFT, listOf(0x04, 0x05))
        assertArrayEquals(byteArrayOf(0x03, 0, 0x04, 0x05, 0, 0, 0, 0), r)
    }

    @Test fun keyboardKeepsSixKeys() {
        val r = HidReports.keyboard(0, (4..12).toList())
        assertEquals(HidDescriptor.KEYBOARD_LEN, r.size)
        assertEquals(9.toByte(), r[7])
    }

    @Test fun mouseClampsDelta() {
        val r = HidReports.mouse(MouseButton.LEFT, dx = 500, dy = -500, wheel = 1)
        assertArrayEquals(byteArrayOf(1, 127, -127, 1, 0), r)
    }

    @Test fun consumerIsLittleEndian() {
        assertArrayEquals(byteArrayOf(0xE9.toByte(), 0), HidReports.consumer(ConsumerUsage.VOL_UP))
    }

    @Test fun descriptorIsBalanced() {
        val d = HidDescriptor.DESCRIPTOR.map { it.toInt() and 0xFF }
        var i = 0; var depth = 0
        while (i < d.size) {
            val prefix = d[i]
            val size = when (prefix and 0x03) { 3 -> 4; else -> prefix and 0x03 }
            when (prefix and 0xFC) { 0xA0 -> depth++; 0xC0 -> depth-- }
            i += 1 + size
        }
        assertEquals(d.size, i)
        assertEquals(0, depth)
    }

    @Test fun usbDescriptorsHaveNoReportId() {
        listOf(HidDescriptor.USB_KEYBOARD, HidDescriptor.USB_MOUSE, HidDescriptor.USB_CONSUMER).forEach { d ->
            var i = 0; var depth = 0
            while (i < d.size) {
                val p = d[i].toInt() and 0xFF
                assertNotEquals(0x84, p and 0xFC) // Report ID item tag = 0x84 (with size 1 -> 0x85)
                when (p and 0xFC) { 0xA0 -> depth++; 0xC0 -> depth-- }
                i += 1 + (if (p and 3 == 3) 4 else p and 3)
            }
            assertEquals(d.size, i)
            assertEquals(0, depth)
        }
        // 蓝牙描述符 = 三个 USB 描述符 + 每个 2 字节 Report ID
        assertEquals(
            HidDescriptor.USB_KEYBOARD.size + HidDescriptor.USB_MOUSE.size + HidDescriptor.USB_CONSUMER.size + 6,
            HidDescriptor.DESCRIPTOR.size,
        )
    }
}
