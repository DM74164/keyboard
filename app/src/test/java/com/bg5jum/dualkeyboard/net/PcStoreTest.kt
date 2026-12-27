package com.bg5jum.dualkeyboard.net

import org.junit.Assert.assertEquals
import org.junit.Test

class PcStoreTest {
    @Test
    fun shortFingerprintMatchesPcReceiver() {
        // 与 pc-receiver/identity.go 的 shortFingerprint 一致
        assertEquals("3F2A-9C01", shortFingerprint("3f2a9c01deadbeef"))
    }
}
