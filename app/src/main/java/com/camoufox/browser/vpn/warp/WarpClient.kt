package com.camoufox.browser.vpn.warp

import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.security.KeyPairGenerator
import java.security.Security
import java.security.spec.NamedParameterSpec
import java.time.Instant
import java.util.Base64
import java.util.Locale

/**
 * Cloudflare WARP anonymous enrolment — the unofficial consumer flow used by
 * open-source clients such as ViRb3/wgcf and warp-plus:
 *
 *   POST https://api.cloudflareclient.com/v0a2158/reg
 *   -> { id, token, account { id, license } }
 *   PATCH /reg/{id}  { warp_enabled: true }   (Bearer token)
 *   GET  /reg/{id}   -> config { interface.addresses, peers[0] ... }
 *
 * No account, e-mail, phone or payment is involved: only an ephemeral
 * X25519 keypair generated on device. The request deliberately carries no
 * device identifiers (install_id/fcm_token empty, model "PC" instead of the
 * hardware model) — unit tests assert this.
 *
 * `api.cloudflareclient.com` is undocumented (Cloudflare confirms it is the
 * consumer WARP endpoint); the API-version suffix is pinned to v0a2158
 * because older fingerprints receive HTTP 429 from data-centre IPs.
 */
class WarpClient(private val transport: WarpTransport = WarpHttp()) {

    data class Identity(
        /** Device/registration id returned by the API (not a user account). */
        val deviceId: String,
        /** Bearer token for subsequent API calls. */
        val token: String,
        /** Raw X25519 private key, standard base64 (WireGuard encoding). */
        val privateKeyB64: String,
        val createdAtMs: Long = System.currentTimeMillis(),
    )

    data class TunnelConfig(
        val addressV4: String,
        val addressV6: String,
        val dnsV4: List<String>,
        val peerPublicKey: String,
        /** ip:port WireGuard endpoint (literal IP preferred). */
        val endpoint: String,
        val mtu: Int = 1280,
    )

    /** Register a fresh anonymous device and enable WARP. */
    fun register(): Identity {
        val (privateB64, publicB64) = generateKeyPair()
        val body = linkedMapOf<String, Any?>(
            "install_id" to "",
            "tos" to Instant.now().toString(),
            "key" to publicB64,
            "fcm_token" to "",
            "type" to "Android",
            // Deliberately not the device model: no hardware identification.
            "model" to "PC",
            "locale" to Locale.US.language,
        )
        val resp = transport.post("$BASE/$API_VERSION/reg", body, headers())
        val deviceId = resp.string("id")
        val token = resp.string("token")
        transport.patch(
            "$BASE/$API_VERSION/reg/$deviceId",
            mapOf("warp_enabled" to true),
            headers() + mapOf("Authorization" to "Bearer $token"),
        )
        return Identity(deviceId, token, privateB64)
    }

    /** Fetch the WireGuard tunnel parameters for an existing identity. */
    fun config(identity: Identity): TunnelConfig {
        val resp = transport.get(
            "$BASE/$API_VERSION/reg/${identity.deviceId}",
            headers() + mapOf("Authorization" to "Bearer ${identity.token}"),
        )
        val config = resp.obj("config")
        val addresses = config.obj("interface").obj("addresses")
        val peer = config.list("peers").first()
        val endpointRaw = peer.obj("endpoint")
        return TunnelConfig(
            addressV4 = addresses.string("v4"),
            addressV6 = addresses.string("v6"),
            dnsV4 = listOf("1.1.1.1", "1.0.0.1"),
            peerPublicKey = peer.string("public_key"),
            endpoint = pickEndpoint(endpointRaw),
        )
    }

    /** Convenience: register + config in one call. */
    fun bootstrap(): Pair<Identity, TunnelConfig> {
        val id = register()
        return id to config(id)
    }

    /**
     * Endpoint selection: prefer a literal IPv4 `host:port` from the API
     * (no DNS needed before the tunnel exists); fall back to the hostname
     * with the standard WARP port 2408.
     */
    internal fun pickEndpoint(endpoint: JsonObject): String {
        val v4 = endpoint.optionalString("v4")
        if (v4 != null) {
            val (host, port) = splitHostPort(v4)
            if (host.contains('.') && !host.startsWith("[")) {
                return if (port != null && port != "0") "$host:$port" else "$host:$WARP_PORT"
            }
        }
        val host = endpoint.optionalString("host")
        if (host != null) return "$host:$WARP_PORT"
        val v6 = endpoint.optionalString("v6")
        if (v6 != null) {
            val (h, p) = splitHostPort(v6)
            return if (p != null && p != "0") "[$h]:$p" else "[$h]:$WARP_PORT"
        }
        error("WARP response has no endpoint")
    }

    private fun splitHostPort(value: String): Pair<String, String?> {
        val idx = value.lastIndexOf(':')
        if (idx <= 0) return value to null
        val host = value.substring(0, idx)
        val trimmed = host.removePrefix("[").removeSuffix("]")
        return trimmed to value.substring(idx + 1)
    }

    private fun headers(): Map<String, String> = mapOf(
        "Content-Type" to "application/json; charset=UTF-8",
        "CF-Client-Version" to CLIENT_VERSION,
        "User-Agent" to "okhttp/3.12.1",
    )

    private fun generateKeyPair(): Pair<String, String> {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(BouncyCastleProvider())
        }
        val kpg = KeyPairGenerator.getInstance("X25519", BouncyCastleProvider.PROVIDER_NAME)
        kpg.initialize(NamedParameterSpec("X25519"))
        val kp = kpg.generateKeyPair()
        // JCE encodes X25519 keys as PKCS#8/SPKI DER; WireGuard needs the
        // RAW 32 bytes. In both DER shapes the raw key is the trailing 32
        // bytes (fixed headers precede it), so truncation is exact.
        // java.util.Base64 (API 26+) also works in plain JVM unit tests.
        val priv = Base64.getEncoder().encodeToString(rawX25519(kp.private.encoded))
        val pub = Base64.getEncoder().encodeToString(rawX25519(kp.public.encoded))
        return priv to pub
    }

    private fun rawX25519(encoded: ByteArray): ByteArray = when {
        encoded.size == 32 -> encoded
        encoded.size > 32 -> encoded.copyOfRange(encoded.size - 32, encoded.size)
        else -> error("unexpected X25519 key encoding size ${encoded.size}")
    }

    companion object {
        const val BASE = "https://api.cloudflareclient.com"
        const val API_VERSION = "v0a2158"
        const val CLIENT_VERSION = "a-6.10-2158"
        const val WARP_PORT = "2408"
    }
}

/** Minimal JSON view of an API response (keeps parsing test-swappable). */
interface JsonObject {
    fun string(key: String): String
    fun optionalString(key: String): String?
    fun obj(key: String): JsonObject
    fun list(key: String): List<JsonObject>
}

interface WarpTransport {
    fun post(url: String, body: Map<String, Any?>, headers: Map<String, String>): JsonObject
    fun patch(url: String, body: Map<String, Any?>, headers: Map<String, String>): JsonObject
    fun get(url: String, headers: Map<String, String>): JsonObject
}

class WarpException(message: String, cause: Throwable? = null) : Exception(message, cause)
