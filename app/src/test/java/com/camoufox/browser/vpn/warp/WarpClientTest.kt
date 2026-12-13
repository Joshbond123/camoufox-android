package com.camoufox.browser.vpn.warp

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WARP enrolment contract tests with a fake transport:
 *  - the registration request must carry NO device identifiers
 *    (install_id/fcm_token empty, model "PC" — never the hardware model);
 *  - warp_enabled must be PATCHed with the returned bearer token;
 *  - the tunnel config maps addresses/endpoint/public key faithfully;
 *  - endpoint selection prefers a literal IPv4 and never emits garbage.
 */
class WarpClientTest {

    private class FakeTransport : WarpTransport {
        val posts = mutableListOf<Triple<String, Map<String, Any?>, Map<String, String>>>()
        val patches = mutableListOf<Triple<String, Map<String, Any?>, Map<String, String>>>()
        val gets = mutableListOf<Pair<String, Map<String, String>>>()
        var registerResponse = """
            {"id":"device-123","token":"bearer-abc","account":{"id":"acc-1","license":"lic-9"}}
        """.trimIndent()
        var configResponse = """
            {"config":{
              "interface":{"addresses":{"v4":"172.16.0.2","v6":"2606:4700:110:8000::1"}},
              "peers":[{"public_key":"bm90LWEtcmVhbC1wdWJsaWMta2V5","endpoint":{"host":"engage.cloudflareclient.com","v4":"162.159.192.1:2408","v6":"[2606:4700:d0::a29f:c001]:2408"}}]
            }}
        """.trimIndent()

        override fun post(url: String, body: Map<String, Any?>, headers: Map<String, String>): JsonObject {
            posts += Triple(url, body, headers)
            return Jso(JSONObject(registerResponse))
        }

        override fun patch(url: String, body: Map<String, Any?>, headers: Map<String, String>): JsonObject {
            patches += Triple(url, body, headers)
            return Jso(JSONObject("{}"))
        }

        override fun get(url: String, headers: Map<String, String>): JsonObject {
            gets += url to headers
            return Jso(JSONObject(configResponse))
        }
    }

    @Test
    fun `registration carries no device identifiers`() {
        val fake = FakeTransport()
        val client = WarpClient(fake)

        val identity = client.register()

        assertEquals(1, fake.posts.size)
        val (url, body, headers) = fake.posts[0]
        assertEquals("${WarpClient.BASE}/${WarpClient.API_VERSION}/reg", url)

        // Anonymous enrolment only — these fields must be empty/neutral.
        assertEquals("", body["install_id"])
        assertEquals("", body["fcm_token"])
        assertEquals("Android", body["type"])
        // Never the hardware model (device fingerprint).
        assertEquals("PC", body["model"])
        assertNotNull(body["key"])
        // X25519 public key: base64 of exactly 32 raw bytes (not a DER blob).
        val publicKeyRaw = java.util.Base64.getDecoder().decode(body["key"] as String)
        assertEquals(32, publicKeyRaw.size)
        assertNotNull(body["tos"])

        // The API version fingerprint header (older versions get 429).
        assertEquals(WarpClient.CLIENT_VERSION, headers["CF-Client-Version"])
        assertEquals("okhttp/3.12.1", headers["User-Agent"])

        assertEquals("device-123", identity.deviceId)
        assertEquals("bearer-abc", identity.token)
        // Private key must also be raw 32 bytes (WireGuard parsePrivateKey).
        val privateKeyRaw = java.util.Base64.getDecoder().decode(identity.privateKeyB64)
        assertEquals(32, privateKeyRaw.size)
    }

    @Test
    fun `warp_enabled patched with bearer token`() {
        val fake = FakeTransport()
        val client = WarpClient(fake)

        client.register()

        assertEquals(1, fake.patches.size)
        val (url, body, headers) = fake.patches[0]
        assertEquals("${WarpClient.BASE}/${WarpClient.API_VERSION}/reg/device-123", url)
        assertEquals(true, body["warp_enabled"])
        assertEquals("Bearer bearer-abc", headers["Authorization"])
    }

    @Test
    fun `config maps addresses peer and literal endpoint`() {
        val fake = FakeTransport()
        val client = WarpClient(fake)
        val identity = WarpClient.Identity("device-123", "bearer-abc", "cHJpdmF0ZQ==")

        val config = client.config(identity)

        assertEquals("172.16.0.2", config.addressV4)
        assertEquals("2606:4700:110:8000::1", config.addressV6)
        assertEquals(listOf("1.1.1.1", "1.0.0.1"), config.dnsV4)
        assertEquals("bm90LWEtcmVhbC1wdWJsaWMta2V5", config.peerPublicKey)
        // Literal IPv4 endpoint preferred over the hostname.
        assertEquals("162.159.192.1:2408", config.endpoint)
        assertEquals(1280, config.mtu)
        assertEquals("Bearer bearer-abc", fake.gets[0].second["Authorization"])
    }

    @Test
    fun `endpoint falls back to host with standard port`() {
        val client = WarpClient(FakeTransport())
        val hostOnly = object : JsonObject {
            override fun string(key: String) = throw UnsupportedOperationException()
            override fun optionalString(key: String) = when (key) {
                "host" -> "engage.cloudflareclient.com"
                else -> null
            }
            override fun obj(key: String) = throw UnsupportedOperationException()
            override fun list(key: String) = throw UnsupportedOperationException()
        }
        assertEquals("engage.cloudflareclient.com:2408", client.pickEndpoint(hostOnly))
    }

    @Test
    fun `endpoint uses ipv6 when only v6 present`() {
        val client = WarpClient(FakeTransport())
        val v6Only = object : JsonObject {
            override fun string(key: String) = throw UnsupportedOperationException()
            override fun optionalString(key: String) = when (key) {
                "v6" -> "[2606:4700:d0::a29f:c001]:2408"
                else -> null
            }
            override fun obj(key: String) = throw UnsupportedOperationException()
            override fun list(key: String) = throw UnsupportedOperationException()
        }
        assertEquals("[2606:4700:d0::a29f:c001]:2408", client.pickEndpoint(v6Only))
    }

    @Test
    fun `endpoint never returns a bare hostname without port`() {
        val client = WarpClient(FakeTransport())
        val host = object : JsonObject {
            override fun string(key: String) = throw UnsupportedOperationException()
            override fun optionalString(key: String) = if (key == "host") "engage.example.com" else null
            override fun obj(key: String) = throw UnsupportedOperationException()
            override fun list(key: String) = throw UnsupportedOperationException()
        }
        val endpoint = client.pickEndpoint(host)
        assertTrue(endpoint.contains(":"))
        assertFalse(endpoint.endsWith(":"))
    }
}
