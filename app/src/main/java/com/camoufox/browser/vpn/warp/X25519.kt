package com.camoufox.browser.vpn.warp

import java.math.BigInteger
import java.security.SecureRandom

/**
 * RFC 7748 X25519 (Curve25519 ECDH) — implemented directly instead of via
 * JCE so key generation never depends on a security provider: on Android the
 * provider registered under the name "BC" is the platform's stripped-down
 * BouncyCastle (AOSP comments out the X25519 support), which makes
 * `KeyPairGenerator.getInstance("X25519", "BC")` throw
 * "no such algorithm: X25519 for provider BC".
 *
 * Operations are plain modular arithmetic over GF(2^255 - 19) with a
 * Montgomery ladder; performance is irrelevant here (one keypair per WARP
 * enrolment).
 */
object X25519 {

    /** p = 2^255 - 19 */
    private val P = BigInteger("7fffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffed", 16)

    /** RFC 7748 a24 = (486662 - 2) / 4 */
    private val A24 = BigInteger.valueOf(121665)

    private val BASEPOINT = byteArrayOf(9) + ByteArray(31)

    private val random = SecureRandom()

    /** Raw 32-byte X25519 private (clamped) and public key pair. */
    fun generateKeyPair(): Pair<ByteArray, ByteArray> {
        val raw = ByteArray(32)
        random.nextBytes(raw)
        val priv = clamp(raw)
        val pub = scalarMultBase(priv)
        return priv to pub
    }

    /** RFC 7748 private-key clamping. */
    fun clamp(k: ByteArray): ByteArray {
        require(k.size == 32) { "X25519 private key must be 32 bytes" }
        val out = k.copyOf()
        out[0] = (out[0].toInt() and 248).toByte()
        out[31] = ((out[31].toInt() and 127) or 64).toByte()
        return out
    }

    /** X25519(k, u): scalar multiplication of point u by scalar k (both raw32 bytes). */
    fun scalarMult(k: ByteArray, u: ByteArray): ByteArray {
        require(k.size == 32 && u.size == 32) { "X25519 inputs must be 32 bytes" }
        val x1 = decodeLe(u)
        val kInt = decodeLe(k)

        var x2 = BigInteger.ONE
        var z2 = BigInteger.ZERO
        var x3 = x1
        var z3 = BigInteger.ONE
        var swap = 0

        for (t in 254 downTo 0) {
            val kt = if (kInt.testBit(t)) 1 else 0
            if (swap != kt) {
                var tmp = x2; x2 = x3; x3 = tmp
                tmp = z2; z2 = z3; z3 = tmp
                swap = kt
            }
            val a = x2.add(z2).mod(P)
            val aa = a.multiply(a).mod(P)
            val b = x2.subtract(z2).mod(P)
            val bb = b.multiply(b).mod(P)
            val e = aa.subtract(bb).mod(P)
            val c = x3.add(z3).mod(P)
            val d = x3.subtract(z3).mod(P)
            val da = d.multiply(a).mod(P)
            val cb = c.multiply(b).mod(P)
            x3 = da.add(cb).mod(P).let { it.multiply(it).mod(P) }
            z3 = da.subtract(cb).mod(P).let { it.multiply(it).mod(P) }.multiply(x1).mod(P)
            x2 = aa.multiply(bb).mod(P)
            z2 = e.multiply(aa.add(A24.multiply(e).mod(P)).mod(P)).mod(P)
        }
        if (swap != 0) {
            var tmp = x2; x2 = x3; x3 = tmp
            tmp = z2; z2 = z3; z3 = tmp
        }
        return encodeLe(x2.multiply(z2.modInverse(P)).mod(P))
    }

    private fun scalarMultBase(k: ByteArray): ByteArray = scalarMult(k, BASEPOINT)

    private fun decodeLe(bytes: ByteArray): BigInteger = BigInteger(1, bytes.reversedArray())

    private fun encodeLe(n: BigInteger): ByteArray {
        val be = n.mod(P).toByteArray()
        val out = ByteArray(32)
        val len = minOf(be.size, 32)
        for (i in 0 until len) out[i] = be[be.size - 1 - i]
        return out
    }
}
