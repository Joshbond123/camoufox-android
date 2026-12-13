package com.camoufox.browser.vpn.tor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The torrc contract is safety-critical:
 *  - bridge-only (obfs4) so the ISP never sees the Tor directory protocol;
 *  - no DataDirectory/ControlSocket/SOCKSPort (TorService's command line
 *    already provides them — duplicating breaks --verify-config);
 *  - ClientTransportPlugin points at the bundled lyrebird binary.
 */
class TorrcBuilderTest {

    private val lyrebird = "/data/app/com.camoufox.browser/lib/arm64/liblyrebird.so"

    private val bridgesAsset = """
        # official default bridges (tor-android-service)
        obfs4 192.95.36.142:443 CDF2E852BF539B82BD10E27E9115A31734E378C2 cert=qUVQ0srL1JI/vO6V6m/24anYXiJD3QP2HgzUKQtQ7GRqqUvs7P+tG43RtAqdhLOALP7DJQ iat-mode=1
        obfs4 38.229.1.78:80 C8CBDB2464FC9804A69531437BCF2BE31FDD2EE4 cert=Hmyfd2ev46gGY7NoVxA9ngrPF2zCZtzskRTzoWXbxNkzeVnGFPWmrTtILRyqCTjHR+s9dg iat-mode=1
        meek_lite 192.0.2.1:2 https://meek.example.cdn/ roundtrip=1
        snowflake 192.0.2.2:1 2B280B23E1107BB62ABFC40DDCC8824814F80A72 fingerprint=AAAA iat-mode=0
    """.trimIndent()

    @Test
    fun `bridge-only configuration with obfs4 transport plugin`() {
        val torrc = TorrcBuilder.build(lyrebird, bridgesAsset)

        assertTrue(torrc.contains("UseBridges 1"))
        assertTrue(torrc.contains("ClientTransportPlugin obfs4 exec $lyrebird"))
        assertTrue(torrc.contains("ClientOnly 1"))
        // Exactly the two obfs4 lines; meek/snowflake assets are ignored
        // (meek-azure is retired, snowflake is flaky from data centres).
        val bridges = torrc.lineSequence().filter { it.startsWith("Bridge ") }.toList()
        assertEquals(2, bridges.size)
        assertTrue(bridges.all { it.startsWith("Bridge obfs4 ") })
        assertEquals(2, TorrcBuilder.bridgeCount(torrc))
    }

    @Test
    fun `never duplicates tor-service command line options`() {
        val torrc = TorrcBuilder.build(lyrebird, bridgesAsset)
        // These are provided by org.torproject.jni.TorService on the
        // command line; duplicating them fails --verify-config.
        assertFalse(torrc.contains("SOCKSPort"))
        assertFalse(torrc.contains("DataDirectory"))
        assertFalse(torrc.contains("ControlSocket"))
        assertFalse(torrc.contains("ControlPort"))
        assertFalse(torrc.contains("GeoIPFile"))
        assertFalse(torrc.contains("GeoIPv6File"))
    }

    @Test
    fun `rejects missing lyrebird path`() {
        try {
            TorrcBuilder.build("  ", bridgesAsset)
            throw AssertionError("expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            // fail-closed: no config without the transport binary path
        }
    }

    @Test
    fun `rejects asset without obfs4 bridges`() {
        try {
            TorrcBuilder.build(lyrebird, "meek_lite 192.0.2.1:2 https://x.example/\n")
            throw AssertionError("expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            // an asset without obfs4 would silently disable pluggable transport
        }
    }

    @Test
    fun `trims whitespace and tolerates blank lines`() {
        val messy = "  \n" + bridgesAsset + "\n   \n"
        val torrc = TorrcBuilder.build(lyrebird, messy)
        assertEquals(2, TorrcBuilder.bridgeCount(torrc))
    }
}
