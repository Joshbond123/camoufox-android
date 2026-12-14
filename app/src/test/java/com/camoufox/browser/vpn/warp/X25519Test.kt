package com.camoufox.browser.vpn.warp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class X25519Test {

    /** RFC 7748 §6.1 test vector (Alice). */
    @Test
    fun rfc7748AliceVector() {
        val alicePriv = hex(
            "77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a"
        )
        val alicePub = hex(
            "8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a"
        )
        val pub = X25519.scalarMult(X25519.clamp(alicePriv), hex("09" + "00".repeat(31)))
        assertArrayEquals(alicePub, pub)
    }

    /** RFC 7748 §6.1: Alice × Bob and Bob × Alice agree on the same secret. */
    @Test
    fun diffieHellmanAgreesBothWays() {
        val alicePriv = X25519.clamp(hex(
            "77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a"
        ))
        val (bobPriv, bobPub) = X25519.generateKeyPair()
        val alicePub = X25519.scalarMult(alicePriv, hex("09" + "00".repeat(31)))

        val secret1 = X25519.scalarMult(alicePriv, bobPub)
        val secret2 = X25519.scalarMult(bobPriv, alicePub)
        assertArrayEquals(secret1, secret2)
    }

    @Test
    fun generatedKeysAre32BytesAndClamped() {
        val (priv, pub) = X25519.generateKeyPair()
        assertEquals(32, priv.size)
        assertEquals(32, pub.size)
        // Clamped: low3 bits of byte0 clear, bit6 of byte31 set, bit7 clear.
        assertEquals(0, priv[0].toInt() and 7)
        assertEquals(64, priv[31].toInt() and 0xc0)
    }

    private fun hex(s: String): ByteArray =
        ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
