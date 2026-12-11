package com.camoufox.browser.vpn

import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Security
import java.security.spec.NamedParameterSpec
import java.util.Base64

/**
 * Ed25519 key pair for Proton's VPN certificate endpoint, plus the
 * Ed25519 -> X25519 secret-key conversion.
 *
 * Direct port of ProtonVPN/go-vpn-lib `ed25519.KeyPair` (GPL-3.0): PKIX PEM
 * encoding via the same fixed ASN.1 prefixes, and `ToX25519()` =
 * clamp(SHA-512(seed)[0..32]) — byte-for-byte identical to the Go library
 * the official ProtonVPN app ships.
 */
class ProtonKeys private constructor(
    private val seed: ByteArray,
    private val publicKey: ByteArray,
) {
    val privateKeyPkixPem: String = toPem("PRIVATE KEY", PRIVATE_PREFIX + seed)
    val publicKeyPkixPem: String = toPem("PUBLIC KEY", PUBLIC_PREFIX + publicKey)

    /** Base64 X25519 secret key for the WireGuard interface. */
    fun toX25519Base64(): String {
        val sha = MessageDigest.getInstance("SHA-512").digest(seed)
        val x = sha.copyOfRange(0, 32)
        x[0] = (x[0].toInt() and 0xF8).toByte()
        x[31] = ((x[31].toInt() and 0x7F) or 0x40).toByte()
        return Base64.getEncoder().encodeToString(x)
    }

    companion object {
        // Verbatim from go-vpn-lib/ed25519/constants.go (GPL-3.0).
        private val PRIVATE_PREFIX = byteArrayOf(
            0x30, 0x2E, 0x02, 0x01, 0x00, 0x30, 0x05, 0x06,
            0x03, 0x2B, 0x65, 0x70, 0x04, 0x22, 0x04, 0x20,
        )
        private val PUBLIC_PREFIX = byteArrayOf(
            0x30, 0x2A, 0x30, 0x05, 0x06, 0x03, 0x2B, 0x65,
            0x70, 0x03, 0x21, 0x00,
        )

        /** Generate a fresh Ed25519 key pair (platform provider, BC fallback). */
        fun generate(): ProtonKeys {
            val pair = try {
                // API 33+ platforms support Ed25519 directly; older devices
                // (and any other failure) fall back to BouncyCastle.
                KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
            } catch (e: Throwable) {
                if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
                    Security.addProvider(BouncyCastleProvider())
                }
                KeyPairGenerator.getInstance("Ed25519", BouncyCastleProvider.PROVIDER_NAME)
                    .generateKeyPair()
            }
            val pub = pair.public.encoded // X.509 DER: 12-byte prefix + 32-byte key
            require(pub.size == PUBLIC_PREFIX.size + 32) { "unexpected Ed25519 public key encoding" }
            val publicKey = pub.copyOfRange(PUBLIC_PREFIX.size, pub.size)
            val priv = pair.private.encoded // PKCS#8: prefix + 32-byte seed
            require(priv.size == PRIVATE_PREFIX.size + 32) { "unexpected Ed25519 private key encoding" }
            val seed = priv.copyOfRange(PRIVATE_PREFIX.size, priv.size)
            return ProtonKeys(seed, publicKey)
        }

        private fun toPem(header: String, der: ByteArray): String {
            val b64 = Base64.getEncoder().encodeToString(der)
            val wrapped = b64.chunked(64).joinToString("\n")
            return "-----BEGIN $header-----\n$wrapped\n-----END $header-----\n"
        }
    }
}
