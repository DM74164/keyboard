package com.bg5jum.dualkeyboard.settings

import com.bg5jum.dualkeyboard.hid.KeyCodes as K
import com.bg5jum.dualkeyboard.hid.Modifier as M
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsAndShortcutsTest {

    @Test
    fun appSettingsClampsOutOfRangeValues() {
        val low = AppSettings(
            touchpadSensitivity = -5f,
            scrollSpeed = 0f,
            keyboardKeyHeightDp = 10,
            viewMode = -1,
        ).clamped()
        assertEquals(AppSettings.MIN_SENSITIVITY, low.touchpadSensitivity, 0.001f)
        assertEquals(AppSettings.MIN_SCROLL_SPEED, low.scrollSpeed, 0.001f)
        assertEquals(AppSettings.MIN_KEY_HEIGHT_DP, low.keyboardKeyHeightDp)
        assertEquals(0, low.viewMode)

        val high = AppSettings(
            touchpadSensitivity = 99f,
            scrollSpeed = 99f,
            keyboardKeyHeightDp = 200,
            viewMode = 9,
        ).clamped()
        assertEquals(AppSettings.MAX_SENSITIVITY, high.touchpadSensitivity, 0.001f)
        assertEquals(AppSettings.MAX_SCROLL_SPEED, high.scrollSpeed, 0.001f)
        assertEquals(AppSettings.MAX_KEY_HEIGHT_DP, high.keyboardKeyHeightDp)
        assertEquals(2, high.viewMode)
    }

    @Test
    fun defaultShortcutsAreValidAndUnique() {
        val defs = ShortcutStore.defaults()
        val catalogUsages = ShortcutStore.keyCatalog.map { it.usage }.toSet()
        assertTrue(defs.isNotEmpty())
        assertEquals(defs.size, defs.map { it.id }.toSet().size)
        assertEquals(ShortcutStore.keyCatalog.size, catalogUsages.size)
        defs.forEach { sc ->
            assertTrue("empty label for ${sc.id}", sc.label.isNotBlank())
            assertTrue("usage ${sc.usage} not in catalog", sc.usage in catalogUsages)
        }
    }

    @Test
    fun formatComboProducesReadableNames() {
        assertEquals("Ctrl+C", ShortcutStore.formatCombo(M.LEFT_CTRL, K.letter('c')))
        assertEquals("Ctrl+Shift+Esc", ShortcutStore.formatCombo(M.LEFT_CTRL or M.LEFT_SHIFT, K.ESC))
        assertEquals("Alt+Tab", ShortcutStore.formatCombo(M.LEFT_ALT, K.TAB))
        assertEquals("Shift+Win⌘+S", ShortcutStore.formatCombo(M.RIGHT_GUI or M.LEFT_SHIFT, K.letter('s')))
        assertEquals("F12", ShortcutStore.formatCombo(0, K.f(12)))
        assertEquals("0x65", ShortcutStore.formatCombo(0, 0x65))
        assertEquals("Win⌘", ShortcutStore.formatCombo(M.LEFT_GUI, 0))
    }
}
