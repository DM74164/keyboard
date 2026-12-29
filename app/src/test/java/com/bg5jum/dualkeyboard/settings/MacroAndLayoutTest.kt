package com.bg5jum.dualkeyboard.settings

import com.bg5jum.dualkeyboard.hid.ConsumerUsage
import com.bg5jum.dualkeyboard.hid.HidDescriptor
import com.bg5jum.dualkeyboard.hid.HidTransport
import com.bg5jum.dualkeyboard.hid.KeyCodes
import com.bg5jum.dualkeyboard.hid.Modifier
import com.bg5jum.dualkeyboard.input.InputController
import com.bg5jum.dualkeyboard.input.MacroRunner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MacroAndLayoutTest {

    @Test
    fun asciiMappingCoversLettersDigitsSymbolsAndNonAscii() {
        assertEquals(0 to KeyCodes.letter('a'), KeyCodes.fromAscii('a'))
        assertEquals(Modifier.LEFT_SHIFT to KeyCodes.letter('a'), KeyCodes.fromAscii('A'))
        assertEquals(0 to KeyCodes.digit('0'), KeyCodes.fromAscii('0'))
        assertEquals(Modifier.LEFT_SHIFT to KeyCodes.digit('1'), KeyCodes.fromAscii('!'))
        assertEquals(0 to KeyCodes.ENTER, KeyCodes.fromAscii('\n'))
        assertEquals(0 to KeyCodes.TAB, KeyCodes.fromAscii('\t'))
        assertEquals(Modifier.LEFT_SHIFT to KeyCodes.SLASH, KeyCodes.fromAscii('?'))
        assertNull(KeyCodes.fromAscii('中'))
    }

    @Test
    fun macroScriptParsesFormatsAndValidates() {
        val script = """
            # 打开终端并运行命令
            key Win+R
            wait 300
            text wt -p
            Enter
            media play
        """.trimIndent()
        val parsed = MacroStore.parseScript(script)
        assertNull(parsed.error)
        assertEquals(5, parsed.steps.size)
        assertEquals(MacroStep.Combo(Modifier.LEFT_GUI, KeyCodes.letter('r')), parsed.steps[0])
        assertEquals(MacroStep.Delay(300), parsed.steps[1])
        assertEquals(MacroStep.TypeText("wt -p"), parsed.steps[2])
        assertEquals(MacroStep.Combo(0, KeyCodes.ENTER), parsed.steps[3])
        assertEquals(MacroStep.Media(ConsumerUsage.PLAY_PAUSE), parsed.steps[4])

        // 格式化后再解析应完全一致
        val reparsed = MacroStore.parseScript(MacroStore.formatScript(parsed.steps))
        assertNull(reparsed.error)
        assertEquals(parsed.steps, reparsed.steps)
    }

    @Test
    fun macroScriptClampsDelayAndRejectsInvalidLines() {
        val clamped = MacroStore.parseScript("wait 1\nwait 99999")
        assertNull(clamped.error)
        assertEquals(
            listOf(MacroStep.Delay(MacroStore.MIN_DELAY_MS), MacroStep.Delay(MacroStore.MAX_DELAY_MS)),
            clamped.steps,
        )

        assertNotNull(MacroStore.parseScript("   \n# comment only").error)
        assertNotNull(MacroStore.parseScript("wait abc").error)
        assertNotNull(MacroStore.parseScript("media unknown").error)
        assertNotNull(MacroStore.parseScript("key Ctrl+NotAKey").error)
        assertNotNull(MacroStore.parseScript("text ").error)
        assertNotNull(MacroStore.parseScript("text 你好").error)

        // 保留 text 末尾空格、支持 Ctrl++ 与单独修饰键 Win
        val special = MacroStore.parseScript("text sudo \nkey Ctrl++\nkey Win")
        assertNull(special.error)
        assertEquals(
            listOf(
                MacroStep.TypeText("sudo "),
                MacroStep.Combo(Modifier.LEFT_CTRL, KeyCodes.EQUAL),
                MacroStep.Combo(Modifier.LEFT_GUI, 0),
            ),
            special.steps,
        )
        val roundTripped = MacroStore.parseScript(MacroStore.formatScript(special.steps))
        assertNull(roundTripped.error)
        assertEquals(special.steps, roundTripped.steps)
    }

    @Test
    fun defaultMacrosRoundTripCleanly() {
        val defs = MacroStore.defaults()
        assertTrue(defs.isNotEmpty())
        assertEquals(defs.size, defs.map { it.id }.toSet().size)
        defs.forEach { m ->
            val reparsed = MacroStore.parseScript(MacroStore.formatScript(m.steps))
            assertNull("default macro ${m.id} failed round-trip: ${reparsed.error}", reparsed.error)
            assertEquals(m.steps, reparsed.steps)
        }
    }

    @Test
    fun macroRunnerExecutesSequenceAndRespectsCancel() {
        val sent = mutableListOf<Pair<Byte, ByteArray>>()
        val transport = object : HidTransport {
            override val isConnected = true
            override fun send(reportId: Byte, payload: ByteArray): Boolean {
                sent += reportId to payload.copyOf()
                return true
            }
            override fun close() {}
        }
        val controller = InputController { transport }
        val sleeps = mutableListOf<Long>()
        val runner = MacroRunner(controller) { ms -> sleeps += ms }

        val macro = Macro(
            "m1",
            "test",
            listOf(
                MacroStep.Combo(Modifier.LEFT_GUI, KeyCodes.letter('r')),
                MacroStep.Delay(200),
                MacroStep.TypeText("Hi!"),
                MacroStep.Media(ConsumerUsage.MUTE),
            ),
        )
        runner.playBlocking(macro)

        // Win+R (2 帧) + 'H','i','!' (6 帧) = 8 条键盘报告；Mute (2 帧) = 2 条多媒体报告
        val kbds = sent.filter { it.first == HidDescriptor.ID_KEYBOARD }
        val media = sent.filter { it.first == HidDescriptor.ID_CONSUMER }
        assertEquals(8, kbds.size)
        assertEquals(Modifier.LEFT_GUI.toByte(), kbds[0].second[0])
        assertEquals(KeyCodes.letter('r').toByte(), kbds[0].second[2])
        assertEquals(Modifier.LEFT_SHIFT.toByte(), kbds[2].second[0]) // 'H'
        assertEquals(KeyCodes.letter('h').toByte(), kbds[2].second[2])
        assertEquals(0.toByte(), kbds[4].second[0]) // 'i'
        assertEquals(Modifier.LEFT_SHIFT.toByte(), kbds[6].second[0]) // '!'
        assertEquals(KeyCodes.digit('1').toByte(), kbds[6].second[2])
        assertEquals(2, media.size)
        assertEquals(ConsumerUsage.MUTE.toByte(), media[0].second[0])
        assertEquals(listOf(30L, 200L, 20L, 20L, 20L, 30L), sleeps)

        // 中途取消后不应继续执行后续步骤
        sent.clear()
        lateinit var cancelRunner: MacroRunner
        cancelRunner = MacroRunner(controller) { cancelRunner.cancel() }
        cancelRunner.playBlocking(macro)
        assertEquals(2, sent.size) // 仅执行完第一步 Win+R（按下+松开）即中止
    }

    @Test
    fun keyboardLayoutModeShouldSplitLogic() {
        assertFalse(KeyboardLayoutMode.STANDARD.shouldSplit(isLandscape = true, screenWidthDp = 1200))
        assertFalse(KeyboardLayoutMode.AUTO_SPLIT.shouldSplit(isLandscape = false, screenWidthDp = 800))
        assertFalse(KeyboardLayoutMode.AUTO_SPLIT.shouldSplit(isLandscape = true, screenWidthDp = 480))
        assertTrue(KeyboardLayoutMode.AUTO_SPLIT.shouldSplit(isLandscape = true, screenWidthDp = 780))
        assertTrue(KeyboardLayoutMode.SPLIT.shouldSplit(isLandscape = false, screenWidthDp = 360))
    }
}
