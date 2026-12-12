package com.camoufox.browser.vpn.srp

import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.openpgp.PGPException
import org.bouncycastle.openpgp.PGPObjectFactory
import org.bouncycastle.openpgp.PGPPublicKey
import org.bouncycastle.openpgp.PGPPublicKeyRing
import org.bouncycastle.openpgp.PGPPublicKeyRingCollection
import org.bouncycastle.openpgp.PGPSignature
import org.bouncycastle.openpgp.PGPSignatureList
import org.bouncycastle.openpgp.operator.jcajce.JcaPGPContentVerifierBuilderProvider
import org.bouncycastle.openpgp.operator.jcajce.JcaKeyFingerprintCalculator
import org.mindrot.jbcrypt.BCrypt
import java.io.ByteArrayInputStream
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Security
import java.util.Base64

/**
 * SRP-6a client for Proton's `auth/v4` login.
 *
 * Port of ProtonMail/go-srp (MIT) — the exact library the official Proton
 * clients use — translated to Kotlin with BigInteger arithmetic instead of
 * saferith. Byte order follows go-srp: all SRP byte arrays are little-endian
 * (verified against go-srp's own tests and a live-style modulus fixture).
 *
 * The signed modulus is verified against Proton's embedded OpenPGP key
 * exactly like `readClearSignedMessage` in go-srp; verification failure
 * aborts the login (fail-closed).
 */
object SrpClient {

    const val SRP_BIT_LENGTH = 2048

    class SrpException(message: String, cause: Throwable? = null) : Exception(message, cause)

    data class SrpProofs(
        val clientEphemeral: String,
        val clientProof: String,
        val expectedServerProof: String,
    )

    /** io.ReadFull-style source; production uses [SecureRandom]. */
    fun interface ByteSource {
        /** Fill [buf] completely or throw. */
        fun readFully(buf: ByteArray)
    }

    private class SecureRandomSource : ByteSource {
        private val random = SecureRandom()
        override fun readFully(buf: ByteArray) {
            random.nextBytes(buf)
        }
    }

    fun generateProofs(
        username: String,
        password: ByteArray,
        version: Int,
        saltB64: String,
        signedModulus: String,
        serverEphemeralB64: String,
        random: ByteSource = SecureRandomSource(),
    ): SrpProofs {
        // 1. Modulus: clearsigned + PGP-verified, then base64-decoded.
        val modulusText = verifyClearSignedMessage(signedModulus)
        val modulusRaw = try {
            Base64.getDecoder().decode(modulusText)
        } catch (e: IllegalArgumentException) {
            throw SrpException("modulus base64 decode failed", e)
        }

        // 2. Password hash (version controls the scheme; 3 and 4 are current).
        val decodedSalt = if (version >= 3) {
            try {
                Base64.getDecoder().decode(saltB64)
            } catch (e: IllegalArgumentException) {
                throw SrpException("salt base64 decode failed", e)
            }
        } else ByteArray(0)
        val hashedPassword = hashPassword(version, password, username, decodedSalt, modulusRaw)

        // 3. Server ephemeral B.
        val serverEphemeral = try {
            Base64.getDecoder().decode(serverEphemeralB64)
        } catch (e: IllegalArgumentException) {
            throw SrpException("server ephemeral base64 decode failed", e)
        }

        return generateProofsInternal(
            hashedPassword = hashedPassword,
            modulusRaw = modulusRaw,
            serverEphemeral = serverEphemeral,
            random = random,
        )
    }

    // ------------------------------------------------------------------
    // Proof generation (go-srp GenerateProofs)
    // ------------------------------------------------------------------

    private fun generateProofsInternal(
        hashedPassword: ByteArray,
        modulusRaw: ByteArray,
        serverEphemeral: ByteArray,
        random: ByteSource,
    ): SrpProofs {
        val bitLength = SRP_BIT_LENGTH
        require(modulusRaw.size == bitLength / 8) { "modulus has incorrect size" }

        val modulus = leToBig(modulusRaw)
        val modulusMinusOne = modulus.subtract(BigInteger.ONE)
        val serverEphemeralInt = leToBig(serverEphemeral)

        checkParams(bitLength, serverEphemeralInt, modulus)

        val lowerBound = BigInteger.valueOf(2L * bitLength)

        // Client secret a in (2*bitLength, N-1), read like crypto/rand.Int.
        var clientSecret: BigInteger
        var clientEphemeralBytes: ByteArray
        var scramblingParam: BigInteger
        do {
            clientSecret = cryptoRandInt(random, modulusMinusOne)
            // A = g^a mod N with g = 2 (go: Exp(newNat(2), secret, modulus)).
            clientEphemeralBytes = bigToLeFixed(BigInteger.TWO.modPow(clientSecret, modulus), bitLength / 8)
            scramblingParam = leToBig(expandHash(clientEphemeralBytes + serverEphemeral))
        } while (scramblingParam.signum() == 0 || clientSecret <= lowerBound || clientSecret >= modulusMinusOne)
        // (lower-bound retry folded into the same loop; probability negligible)

        val multiplier = leToBig(expandHash(bigToLeFixed(BigInteger.TWO, bitLength / 8) + modulusRaw))
            .mod(modulus)
        if (multiplier <= BigInteger.ONE || multiplier >= modulusMinusOne) {
            throw SrpException("SRP multiplier is out of bounds")
        }

        val x = leToBig(hashedPassword)
        val generator = BigInteger.TWO

        // base = B - k * g^x  (mod N)
        val gx = generator.modPow(x, modulus)
        val base = serverEphemeralInt.subtract(multiplier.multiply(gx)).mod(modulus)

        // exponent = u*x + a  (mod N-1)
        val exponent = scramblingParam.multiply(x).add(clientSecret).mod(modulusMinusOne)

        val sharedSecret = base.modPow(exponent, modulus)
        val sharedSecretBytes = bigToLeFixed(sharedSecret, bitLength / 8)

        val clientProof = expandHash(clientEphemeralBytes + serverEphemeral + sharedSecretBytes)
        val serverProof = expandHash(clientEphemeralBytes + clientProof + sharedSecretBytes)

        return SrpProofs(
            clientEphemeral = Base64.getEncoder().encodeToString(clientEphemeralBytes),
            clientProof = Base64.getEncoder().encodeToString(clientProof),
            expectedServerProof = Base64.getEncoder().encodeToString(serverProof),
        )
    }

    /** Port of crypto/rand.Int: k bytes per attempt with top-bit mask, retry when >= max. */
    internal fun cryptoRandInt(random: ByteSource, max: BigInteger): BigInteger {
        val maxMinusOne = max.subtract(BigInteger.ONE)
        val bitLen = maxMinusOne.bitLength()
        if (bitLen == 0) return BigInteger.ZERO
        val k = (bitLen + 7) / 8
        var b = bitLen % 8
        if (b == 0) b = 8
        val bytes = ByteArray(k)
        while (true) {
            random.readFully(bytes)
            bytes[0] = (bytes[0].toInt() and ((1 shl b) - 1)).toByte()
            val n = BigInteger(1, bytes)
            if (n < max) return n
        }
    }

    private fun checkParams(bitLength: Int, ephemeral: BigInteger, modulus: BigInteger) {
        val generator = BigInteger.TWO
        if (modulus.bitLength() != bitLength) throw SrpException("SRP modulus has incorrect size")
        // N must be 3 mod 8 (bit0=1, bit1=1, bit2=0).
        if (!modulus.testBit(0) || !modulus.testBit(1) || modulus.testBit(2)) {
            throw SrpException("SRP modulus is not 3 mod 8")
        }
        val modulusMinusOne = modulus.subtract(BigInteger.ONE)
        if (ephemeral <= BigInteger.ONE || ephemeral >= modulusMinusOne) {
            throw SrpException("SRP server ephemeral is out of bounds")
        }
        val halfModulus = modulus.shiftRight(1)
        if (!halfModulus.isProbablePrime(25)) throw SrpException("SRP modulus is not a safe prime")
        // Lucas-style check: 2^((N-1)/2) must be -1 mod N.
        if (generator.modPow(halfModulus, modulus) != modulusMinusOne) {
            throw SrpException("SRP modulus is not prime")
        }
    }

    // ------------------------------------------------------------------
    // Password hashing (go-srp hash.go)
    // ------------------------------------------------------------------

    internal fun hashPassword(
        version: Int,
        password: ByteArray,
        userName: String,
        salt: ByteArray,
        modulus: ByteArray,
    ): ByteArray = when (version) {
        3, 4 -> hashPasswordVersion3(password, salt, modulus)
        else -> throw SrpException("unsupported SRP auth version $version (supported: 3, 4)")
    }

    private fun hashPasswordVersion3(password: ByteArray, salt: ByteArray, modulus: ByteArray): ByteArray {
        // bcrypt salt = base64-dotslash(salt || "proton"), 16 bytes -> 22 chars.
        val saltPlusProton = salt + "proton".toByteArray(Charsets.US_ASCII)
        val encodedSalt = b64DotSlash(saltPlusProton)
        // jbcrypt accepts the canonical $2a$ prefix; Proton's go-bcrypt uses $2y$.
        // The bcrypt body is identical for both markers, so we re-label the prefix
        // to reproduce go's "$2y$10$..." string byte for byte.
        val bcryptInput = "\$2a\$10\$$encodedSalt"
        val bcryptHash = BCrypt.hashpw(String(password, Charsets.UTF_8), bcryptInput)
        val protonStyle = if (bcryptHash.startsWith("\$2a\$")) "\$2y\$" + bcryptHash.substring(4) else bcryptHash
        return expandHash(protonStyle.toByteArray(Charsets.US_ASCII) + modulus)
    }

    /** RFC 4648 base64 with Proton/bcrypt alphabet (./[A-Za-z0-9]), no padding. */
    internal fun b64DotSlash(data: ByteArray): String {
        val alphabet = "./ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        val out = StringBuilder((data.size * 4 + 2) / 3)
        var i = 0
        while (i < data.size) {
            val b0 = data[i].toInt() and 0xFF
            val b1 = if (i + 1 < data.size) data[i + 1].toInt() and 0xFF else 0
            val b2 = if (i + 2 < data.size) data[i + 2].toInt() and 0xFF else 0
            out.append(alphabet[b0 ushr 2])
            out.append(alphabet[((b0 and 0x03) shl 4) or (b1 ushr 4)])
            if (i + 1 < data.size) out.append(alphabet[((b1 and 0x0F) shl 2) or (b2 ushr 6)])
            if (i + 2 < data.size) out.append(alphabet[b2 and 0x3F])
            i += 3
        }
        return out.toString()
    }

    /**
     * expandHash: SHA-512(data||0) || SHA-512(data||1) || SHA-512(data||2) ||
     * SHA-512(data||3) — 256 bytes, exactly as go-srp.
     */
    internal fun expandHash(data: ByteArray): ByteArray {
        val sha = MessageDigest.getInstance("SHA-512")
        val out = ByteArray(256)
        for (i in 0 until 4) {
            sha.reset()
            sha.update(data)
            sha.update(i.toByte())
            val block = sha.digest()
            block.copyInto(out, i * 64)
        }
        return out
    }

    // ------------------------------------------------------------------
    // Signed modulus verification (go-srp readClearSignedMessage)
    // ------------------------------------------------------------------

    /**
     * Embedded Proton modulus-signing key, identical to go-srp's
     * `modulusPubkey` constant (part of the go-srp MIT source).
     */
    private const val MODULUS_PUBKEY = """
-----BEGIN PGP PUBLIC KEY BLOCK-----

xjMEXAHLgxYJKwYBBAHaRw8BAQdAFurWXXwjTemqjD7CXjXVyKf0of7n9Ctm
L8v9enkzggHNEnByb3RvbkBzcnAubW9kdWx1c8J3BBAWCgApBQJcAcuDBgsJ
BwgDAgkQNQWFxOlRjyYEFQgKAgMWAgECGQECGwMCHgEAAPGRAP9sauJsW12U
MnTQUZpsbJb53d0Wv55mZIIiJL2XulpWPQD/V6NglBd96lZKBmInSXX/kXat
Sv+y0io+LR8i2+jV+AbOOARcAcuDEgorBgEEAZdVAQUBAQdAeJHUz1c9+KfE
kSIgcBRE3WuXC4oj5a2/U3oASExGDW4DAQgHwmEEGBYIABMFAlwBy4MJEDUF
hcTpUY8mAhsMAAD/XQD8DxNI6E78meodQI+wLsrKLeHn32iLvUqJbVDhfWSU
WO4BAMcm1u02t4VKw++ttECPt+HUgPUq5pqQWe5Q2cW4TMsE
=Y4Mw
-----END PGP PUBLIC KEY BLOCK-----
"""

    internal fun verifyClearSignedMessage(signedMessage: String): String {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(BouncyCastleProvider())
        }
        val sigStart = signedMessage.indexOf("-----BEGIN PGP SIGNATURE-----")
        if (sigStart <= 0) throw SrpException("pm-srp: no signature block")
        val sigEnd = signedMessage.indexOf("-----END PGP SIGNATURE-----")
        if (sigEnd <= sigStart) throw SrpException("pm-srp: no signature end")
        val after = signedMessage.substring(sigEnd + "-----END PGP SIGNATURE-----".length)
        if (after.isNotBlank()) throw SrpException("pm-srp: extra data after modulus")

        // Cleartext: between the blank line after the hash header and the signature.
        val msgHeader = signedMessage.indexOf("-----BEGIN PGP SIGNED MESSAGE-----")
        val hashLine = signedMessage.indexOf('\n', signedMessage.indexOf("Hash:", msgHeader))
        val textStart = signedMessage.indexOf('\n', hashLine + 1) + 1
        if (textStart <= 0) throw SrpException("pm-srp: malformed clearsigned message")
        val text = signedMessage.substring(textStart, sigStart)

        // Canonical form exactly as go-crypto clearsign.Decode builds
        // block.Bytes (what go-srp verifies against): dash-unescape, strip
        // trailing spaces/tabs per line, join lines with CRLF, and do NOT
        // append a trailing CRLF after the last line (the final CRLF is
        // never part of the hash).
        val canonical = text
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .trimEnd('\n')
            .split('\n')
            .joinToString("\r\n") { raw ->
                val line = if (raw.startsWith("- ")) raw.substring(2) else raw
                line.trimEnd(' ', '\t')
            }

        val signatureArmored = signedMessage.substring(sigStart, sigEnd + "-----END PGP SIGNATURE-----".length)

        return try {
            val sig = parseSignature(signatureArmored)
            val key = findVerificationKey(sig)
            val verifier = JcaPGPContentVerifierBuilderProvider().setProvider(BouncyCastleProvider.PROVIDER_NAME)
            sig.init(verifier, key)
            sig.update(canonical.toByteArray(Charsets.ISO_8859_1))
            if (!sig.verify()) throw SrpException("pm-srp: invalid modulus signature")
            // Cleartext body is base64 of the raw modulus.
            text.trim()
        } catch (e: SrpException) {
            throw e
        } catch (e: Exception) {
            throw SrpException("pm-srp: modulus signature verification failed", e)
        }
    }

    private fun parseSignature(armored: String): PGPSignature {
        val stream = org.bouncycastle.openpgp.PGPUtil.getDecoderStream(
            ByteArrayInputStream(armored.toByteArray(Charsets.US_ASCII))
        )
        val factory = PGPObjectFactory(stream, JcaKeyFingerprintCalculator())
        val obj = factory.nextObject()
            ?: throw PGPException("empty signature stream")
        val list = when (obj) {
            is PGPSignatureList -> obj
            else -> throw PGPException("unexpected object in signature armor: $obj")
        }
        return list[0]
    }

    private fun findVerificationKey(signature: PGPSignature): PGPPublicKey {
        val keyData = MODULUS_PUBKEY.trimIndent().toByteArray(Charsets.US_ASCII)
        val keyStream = org.bouncycastle.openpgp.PGPUtil.getDecoderStream(ByteArrayInputStream(keyData))
        val factory = PGPObjectFactory(keyStream, JcaKeyFingerprintCalculator())
        val rings = mutableListOf<PGPPublicKeyRing>()
        while (true) {
            val obj = factory.nextObject() ?: break
            when (obj) {
                is PGPPublicKeyRing -> rings.add(obj)
                is PGPPublicKeyRingCollection -> obj.forEach { rings.add(it) }
            }
        }
        for (ring in rings) {
            for (key in ring) {
                if (key.keyID == signature.keyID) return key
            }
        }
        throw PGPException("modulus signing key not found")
    }

    // ------------------------------------------------------------------
    // Little-endian BigInteger helpers (go-srp toInt/fromInt)
    // ------------------------------------------------------------------

    internal fun leToBig(bytes: ByteArray): BigInteger =
        BigInteger(1, bytes.reversedArray())

    internal fun bigToLeFixed(value: BigInteger, size: Int): ByteArray {
        val be = value.toByteArray() // big-endian, possible leading 0x00
        val beClean = if (be.size > 1 && be[0] == 0.toByte()) be.copyOfRange(1, be.size) else be
        require(beClean.size <= size) { "value does not fit in $size bytes" }
        val out = ByteArray(size)
        for (i in beClean.indices) {
            out[i] = beClean[beClean.size - 1 - i]
        }
        return out
    }
}
