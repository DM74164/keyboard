package com.bg5jum.dualkeyboard.hid

import com.bg5jum.dualkeyboard.input.InputController
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InputControllerTest {
    private class Fake : HidTransport {
        val sent = mutableListOf<Pair<Byte, ByteArray>>()
        override val isConnected = true
        override fun send(reportId: Byte, payload: ByteArray): Boolean { sent += reportId to payload; return true }
        override fun close() {}
        fun last(id: Byte) = sent.last { it.first == id }.second
    }

    private val t = Fake()
    private val c = InputController { t }

    @Test fun latchedModifierReleasesAfterKey() {
        c.toggleModifier(Modifier.LEFT_CTRL)
        c.keyDown(KeyCodes.letter('c'))
        assertArrayEquals(byteArrayOf(1, 0, 6, 0, 0, 0, 0, 0), t.last(1))
        c.keyUp(KeyCodes.letter('c'))
        assertEquals(0, c.modifiers)
        assertArrayEquals(ByteArray(8), t.last(1))
    }

    @Test fun secondTapLocksThirdTapClears() {
        c.toggleModifier(Modifier.LEFT_SHIFT)
        c.toggleModifier(Modifier.LEFT_SHIFT)
        c.keyDown(KeyCodes.letter('a')); c.keyUp(KeyCodes.letter('a'))
        assertEquals(Modifier.LEFT_SHIFT, c.modifiers)
        c.toggleModifier(Modifier.LEFT_SHIFT)
        assertEquals(0, c.modifiers)
    }

    @Test fun largeMoveIsSplitAndFractionsAccumulate() {
        c.move(300f, 0f)
        val moves = t.sent.filter { it.first == HidDescriptor.ID_MOUSE }
        assertEquals(listOf(127, 127, 46), moves.map { it.second[1].toInt() })
        t.sent.clear()
        c.move(0.4f, 0f); c.move(0.4f, 0f)
        assertEquals(0, t.sent.size)
        c.move(0.4f, 0f)
        assertEquals(1, t.sent.size)
    }

    @Test fun largeScrollIsSplitAcrossFrames() {
        c.scroll(260f, -130f)
        val scrolls = t.sent.filter { it.first == HidDescriptor.ID_MOUSE }
        assertEquals(listOf(127, 127, 6), scrolls.map { it.second[3].toInt() })
        assertEquals(listOf(-127, -3, 0), scrolls.map { it.second[4].toInt() })
    }

    @Test fun releaseAllResetsRemaindersAndNotifiesUi() {
        var notified = false
        c.onReleasedAll = { notified = true }
        c.move(0.8f, 0.8f)
        c.scroll(0.4f, 0.4f)
        c.keyDown(KeyCodes.letter('a'))
        c.releaseAll()
        assertTrue(notified)
        t.sent.clear()
        // 之前的 0.8 小数余量已被清零，再移动 0.4 不应触发发送
        c.move(0.4f, 0.4f)
        assertEquals(0, t.sent.size)
    }

    @Test fun comboClearsLatchedAndPreservesHeldKeys() {
        c.toggleModifier(Modifier.LEFT_SHIFT)
        c.combo(Modifier.LEFT_CTRL, KeyCodes.letter('c'))
        val kbds = t.sent.filter { it.first == HidDescriptor.ID_KEYBOARD }
        // 触发时带 Shift|Ctrl + C，随后复位为全 0 且 latched 清空
        val press = kbds[kbds.size - 2].second
        assertEquals((Modifier.LEFT_SHIFT or Modifier.LEFT_CTRL).toByte(), press[0])
        assertEquals(KeyCodes.letter('c').toByte(), press[2])
        assertArrayEquals(ByteArray(8), kbds.last().second)
        assertEquals(0, c.modifiers)
    }

    @Test fun clickPressesAndReleases() {
        c.click(MouseButton.RIGHT)
        assertEquals(listOf(2, 0), t.sent.map { it.second[0].toInt() })
    }

    @Test fun consumerPressesAndReleases() {
        c.consumer(ConsumerUsage.PLAY_PAUSE)
        val media = t.sent.filter { it.first == HidDescriptor.ID_CONSUMER }
        assertEquals(2, media.size)
        assertArrayEquals(byteArrayOf(0xCD.toByte(), 0), media[0].second)
        assertArrayEquals(byteArrayOf(0, 0), media[1].second)
    }

    @Test fun sendExactComboIgnoresLockedModifiersAndAvoidsUiCallback() {
        c.toggleModifier(Modifier.LEFT_SHIFT)
        c.toggleModifier(Modifier.LEFT_SHIFT) // locked Shift
        c.toggleModifier(Modifier.LEFT_CTRL)  // latched Ctrl
        var callbackCalls = 0
        c.onModifiersChanged = { _, _ -> callbackCalls++ }
        t.sent.clear()

        // 宏发送精确小写 w，不应叠加已锁定的 Shift / 单次 Ctrl，也不触发 UI 回调
        c.sendExactCombo(0, KeyCodes.letter('w'))
        val kbds = t.sent.filter { it.first == HidDescriptor.ID_KEYBOARD }
        assertEquals(2, kbds.size)
        assertArrayEquals(byteArrayOf(0, 0, KeyCodes.letter('w').toByte(), 0, 0, 0, 0, 0), kbds[0].second)
        assertEquals((Modifier.LEFT_SHIFT or Modifier.LEFT_CTRL).toByte(), kbds[1].second[0])
        assertEquals(0, callbackCalls)

        // 单修饰键轻按（如 key Win 打开开始菜单）
        t.sent.clear()
        c.sendExactCombo(Modifier.LEFT_GUI, 0)
        assertArrayEquals(byteArrayOf(Modifier.LEFT_GUI.toByte(), 0, 0, 0, 0, 0, 0, 0), t.sent[0].second)
    }

    @Test fun keyCodes() {
        assertEquals(0x04, KeyCodes.letter('A'))
        assertEquals(0x1D, KeyCodes.letter('z'))
        assertEquals(0x27, KeyCodes.digit('0'))
        assertEquals(0x45, KeyCodes.f(12))
    }
}
