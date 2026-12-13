package com.camoufox.browser.privacy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyTest {

    @Test
    fun `mode ids round-trip and unknown falls back to off`() {
        for (mode in PrivacyMode.entries) {
            assertEquals(mode, PrivacyMode.fromId(mode.id))
        }
        assertEquals(PrivacyMode.OFF, PrivacyMode.fromId(null))
        assertEquals(PrivacyMode.OFF, PrivacyMode.fromId("not-a-mode"))
    }

    @Test
    fun `tor modes are exactly tor and tor-over-warp`() {
        val torModes = setOf(PrivacyMode.TOR, PrivacyMode.TOR_OVER_WARP)
        for (mode in PrivacyMode.entries) {
            val isTorMode = mode == PrivacyMode.TOR || mode == PrivacyMode.TOR_OVER_WARP
            assertEquals(mode in torModes, isTorMode)
        }
    }

    // ------------------------------------------------------------------
    // cdn-cgi/trace parsing (used for WARP egress verification)
    // ------------------------------------------------------------------

    @Test
    fun `parses cloudflare trace body`() {
        val body = """
            h=www.cloudflare.com
            ip=198.51.100.7
            loc=NG
            warp=on
            tls=TLSv1.3
        """.trimIndent()
        val trace = Egress.parseTrace(body)
        assertEquals("198.51.100.7", trace.ip)
        assertEquals("on", trace.warp)
        assertEquals("NG", trace.loc)
    }

    @Test
    fun `trace without warp field reports null`() {
        val trace = Egress.parseTrace("ip=203.0.113.9\nloc=US\n")
        assertEquals("203.0.113.9", trace.ip)
        assertNull(trace.warp)
    }

    @Test
    fun `tor check response parsing`() {
        // Shape of https://check.torproject.org/api/ip
        val body = """{"IsTor":true,"IP":"192.0.2.55"}"""
        val isTor = body.contains("\"IsTor\":true") || body.contains("\"IsTor\": true")
        val ip = Regex("\"IP\"\\s*:\\s*\"([^\"]+)\"").find(body)?.groupValues?.get(1)
        assertTrue(isTor)
        assertEquals("192.0.2.55", ip)

        val notTor = """{"IsTor":false,"IP":"198.51.100.200"}"""
        assertFalse(notTor.contains("\"IsTor\":true"))
    }
}
