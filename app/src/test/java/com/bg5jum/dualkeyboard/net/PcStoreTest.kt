package com.bg5jum.dualkeyboard.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PcStoreTest {
    @Test
    fun shortFingerprintMatchesPcReceiver() {
        // 与 pc-receiver/identity.go 的 shortFingerprint 一致
        assertEquals("3F2A-9C01", shortFingerprint("3f2a9c01deadbeef"))
        assertEquals("AB", shortFingerprint("ab"))
        assertEquals("", shortFingerprint(""))
    }

    @Test
    fun parseHostPortHandlesIpv4Ipv6AndValidation() {
        assertEquals("192.168.1.5" to 39500, parseHostPort(" 192.168.1.5 "))
        assertEquals("192.168.1.5" to 40000, parseHostPort("192.168.1.5:40000"))
        assertEquals("fe80::1" to 39500, parseHostPort("fe80::1"))
        assertEquals("::1" to 39500, parseHostPort("[::1]"))
        assertEquals("::1" to 12345, parseHostPort("[::1]:12345"))
        assertNull(parseHostPort(""))
        assertNull(parseHostPort("192.168.1.5:0"))
        assertNull(parseHostPort("192.168.1.5:70000"))
        assertNull(parseHostPort("192.168.1.5:abc"))
        assertNull(parseHostPort("[::1]:abc"))
        assertNull(parseHostPort(":39500"))
    }
}
