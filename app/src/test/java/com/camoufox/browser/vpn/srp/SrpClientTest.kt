package com.camoufox.browser.vpn.srp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

/**
 * Cross-implementation tests: the expected values were produced by running
 * ProtonMail/go-srp itself (the upstream Go library) with a fixed byte
 * source, so this test proves the Kotlin port is bit-for-bit identical —
 * password hashing, little-endian arithmetic and proof derivation included.
 */
class SrpClientTest {

    private val testModulusClearSign = """
-----BEGIN PGP SIGNED MESSAGE-----
Hash: SHA256

W2z5HBi8RvsfYzZTS7qBaUxxPhsfHJFZpu3Kd6s1JafNrCCH9rfvPLrfuqocxWPgWDH2R8neK7PkNvjxto9TStuY5z7jAzWRvFWN9cQhAKkdWgy0JY6ywVn22+HFpF4cYesHrqFIKUPDMSSIlWjBVmEJZ/MusD44ZT29xcPrOqeZvwtCffKtGAIjLYPZIEbZKnDM1Dm3q2K/xS5h+xdhjnndhsrkwm9U9oyA2wxzSXFL+pdfj2fOdRwuR5nW0J2NFrq3kJjkRmpO/Genq1UW+TEknIWAb6VzJJJA244K/H8cnSx2+nSNZO3bbo6Ys228ruV9A8m6DhxmS+bihN3ttQ==
-----BEGIN PGP SIGNATURE-----
Version: ProtonMail
Comment: https://protonmail.com

wl4EARYIABAFAlwB1j0JEDUFhcTpUY8mAAD8CgEAnsFnF4cF0uSHKkXa1GIa
GO86yMV4zDZEZcDSJo0fgr8A/AlupGN9EdHlsrZLmTA1vhIx+rOgxdEff28N
kvNM7qIK
=q6vu
-----END PGP SIGNATURE-----
""".trimIndent()

    private val expectedModulusB64 =
        "W2z5HBi8RvsfYzZTS7qBaUxxPhsfHJFZpu3Kd6s1JafNrCCH9rfvPLrfuqocxWPgWDH2R8neK7PkNvjxto9TStuY5z7jAzWRvFWN9cQhAKkdWgy0JY6ywVn22+HFpF4cYesHrqFIKUPDMSSIlWjBVmEJZ/MusD44ZT29xcPrOqeZvwtCffKtGAIjLYPZIEbZKnDM1Dm3q2K/xS5h+xdhjnndhsrkwm9U9oyA2wxzSXFL+pdfj2fOdRwuR5nW0J2NFrq3kJjkRmpO/Genq1UW+TEknIWAb6VzJJJA244K/H8cnSx2+nSNZO3bbo6Ys228ruV9A8m6DhxmS+bihN3ttQ=="

    private val testServerEphemeral =
        "l13IQSVFBEV0ZZREuRQ4ZgP6OpGiIfIjbSDYQG3Yp39FkT2B/k3n1ZhwqrAdy+qvPPFq/le0b7UDtayoX4aOTJihoRvifas8Hr3icd9nAHqd0TUBbkZkT6Iy6UpzmirCXQtEhvGQIdOLuwvy+vZWh24G2ahBM75dAqwkP961EJMh67/I5PA5hJdQZjdPT5luCyVa7BS1d9ZdmuR0/VCjUOdJbYjgtIH7BQoZs+KacjhUN8gybu+fsycvTK3eC+9mCN2Y6GdsuCMuR3pFB0RF9eKae7cA6RbJfF1bjm0nNfWLXzgKguKBOeF3GEAsnCgK68q82/pq9etiUDizUlUBcA=="

    /** Output of the go-srp oracle run with the same fixed byte source. */
    private val oracleClientEphemeral =
        "tUGGmwZDfvY3i5rl9idZwP3bk7nG79J1SsYchjczS61KDpFDMUgKub5ULqvCN5tMzQ/Fnwsh+9Cx+kr8zId48QR6TQ/4hWdAqUArzHS1I6QFhlqbh6L0wWbZntrJPgq+KdBPzevXqsvKzg4OwYiUEkWhUGeGE3Cl22XsdaJy6qDsK4T/vdhaGNtpOpT54S9AFAGWkqA5cMqkzee23nuigqW1bIMYujDKDgxHEM7OyEQ0Za8Ukz08ZdQZ5n8HNL6h5A0tsswIeIcqBgxquKwT9oWjkfUERl3Uuc2Xhft4mIBexpgoTQ857sNOS/weaaM8lTUJzCDZYiuTlhXotUYRtQ=="
    private val oracleClientProof =
        "euHhJ7/JvqXIN2IkVt5FyWlKC1ikLHTA3JuMpf97giiTrx5qGo9n3DfqpS5ZLXjOgXuOVQP88uvevmBB6oHQAkO7xZigHytfXn6IkEdJ+9dOiMojod4zBNA32MBlhDjeSfnuxDxoRiEu0JYSc+Z6sdpw4fZQzy0AqeyyziDRc1s2JjyHY2mhgDyD1lUFwxN8IQbXApp7uZwTChrEaNKndjVjIYpZC8PLKifUYmS3ixbxVGda3h4IbTNR04bBooqj6kuLk6LmOvI1kv9DC1mgQplFEEggLqmOvtXjKEL5NkzOLOCRU5DdiN2Ld8TRLStIqqVALUoPSlScvpsUH0IE8g=="
    private val oracleExpectedServerProof =
        "Qhnm0C5m7aiwXVFutQn3teZ2o+NLHT0xy4tJYZn+Bdz/cZPMoSePAKbnTkdwYfvTAhSY6MFJK+RZM9FQ5rQJiPj1lgYi1QWkm00IY1e7XQi9Cqz4c23TJNim0DBDBn9r2/PTM0AyZTj5WswTW8pwfBZgrX6ohFmB+2ESblVmKh6Z244lHe8pwjkde2wKvYbIE+T8pWb2n204hrbUXtLTsCNBzVpTRzdAl7qvuG3FsR4lZDHj4RHN8Iz6MVczGhODD1hr9Civ1JiFJ6sTXJFIo10+J3SXNN3lFUof23fRhbIutsSTaxOY/O0O3TkUi+7OtfIPRfCU6sx4LSO4sMxLMw=="

    /** Deterministic byte source identical to the oracle's bytes.Reader. */
    private class FixedSource : SrpClient.ByteSource {
        private val data = ByteArray(2048) { i -> ((i * 37 + 11) and 0xFF).toByte() }
        private var pos = 0
        override fun readFully(buf: ByteArray) {
            require(pos + buf.size <= data.size) { "fixed source exhausted" }
            System.arraycopy(data, pos, buf, 0, buf.size)
            pos += buf.size
        }
    }

    @Test
    fun clearSignedModulusVerifiesAndDecodes() {
        val decoded = SrpClient.verifyClearSignedMessage(testModulusClearSign)
        assertEquals(expectedModulusB64, decoded)
    }

    @Test
    fun tamperedModulusSignatureIsRejected() {
        val tampered = testModulusClearSign.replaceFirst("W2z5HBi8", "W2z5HBi9")
        try {
            SrpClient.verifyClearSignedMessage(tampered)
            // Signature check may still pass if only the body changed (the
            // signature covers the body, so this must fail).
            throw AssertionError("expected SrpException")
        } catch (e: SrpClient.SrpException) {
            // expected
        }
    }

    @Test
    fun proofsMatchGoOracle() {
        val proofs = SrpClient.generateProofs(
            username = "jakubqa",
            password = "abc123".toByteArray(Charsets.UTF_8),
            version = 4,
            saltB64 = "yKlc5/CvObfoiw==",
            signedModulus = testModulusClearSign,
            serverEphemeralB64 = testServerEphemeral,
            random = FixedSource(),
        )
        assertEquals(oracleClientEphemeral, proofs.clientEphemeral)
        assertEquals(oracleClientProof, proofs.clientProof)
        assertEquals(oracleExpectedServerProof, proofs.expectedServerProof)
    }

    @Test
    fun littleEndianHelpersRoundTrip() {
        val value = BigInteger("123456789012345678901234567890")
        val bytes = SrpClient.bigToLeFixed(value, 256)
        assertEquals(256, bytes.size)
        assertEquals(value, SrpClient.leToBig(bytes))
    }

    @Test
    fun dotSlashBase64MatchesBcryptAlphabet() {
        // 16 zero bytes -> 22 chars of bcrypt base64.
        val encoded = SrpClient.b64DotSlash(ByteArray(16))
        assertEquals(22, encoded.length)
        assertTrue(encoded.all { it in "./ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789" })
    }

    @Test
    fun expandHashLengthAndDeterminism() {
        val a = SrpClient.expandHash("camoufox".toByteArray())
        val b = SrpClient.expandHash("camoufox".toByteArray())
        assertEquals(256, a.size)
        assertTrue(a.contentEquals(b))
    }
}
