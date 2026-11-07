package com.bg5jum.dualkeyboard.hid

import com.bg5jum.dualkeyboard.input.InputController
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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

    @Test fun clickPressesAndReleases() {
        c.click(MouseButton.RIGHT)
        assertEquals(listOf(2, 0), t.sent.map { it.second[0].toInt() })
    }

    @Test fun keyCodes() {
        assertEquals(0x04, KeyCodes.letter('A'))
        assertEquals(0x1D, KeyCodes.letter('z'))
        assertEquals(0x27, KeyCodes.digit('0'))
        assertEquals(0x45, KeyCodes.f(12))
    }
}
