package com.camoufox.browser.vpn

import android.os.Build
import com.camoufox.browser.vpn.srp.SrpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.CertificatePinner
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Proton VPN REST client (api.proton.me).
 *
 * Endpoints, request/response field names and required headers are taken
 * 1:1 from the official clients (ProtonVPN/android-app `ProtonVPNRetrofit`
 * and ProtonMail/protoncore_android `AuthenticationApi` / `ProtonApiBackend`).
 * Authentication is SRP-6a via [SrpClient]; requests carry the official
 * `x-pm-appversion` / `x-pm-uid` / Bearer headers plus the SPKI pins the
 * Proton core library ships.
 */
class ProtonApi(private val store: CredentialStore) {

    class ApiException(val code: Int, message: String) : IOException(message)
    class NeedSecondFactorException : IOException("Second factor required")
    class InvalidServerProofException : IOException("SRP server proof mismatch")

    data class AuthInfo(
        val modulus: String,
        val serverEphemeral: String,
        val version: Int,
        val salt: String,
        val srpSession: String,
        val requiresSecondFactor: Boolean,
    )

    data class LoginResult(val requiresSecondFactor: Boolean)

    data class ConnectingDomain(
        val entryIp: String?,
        val domain: String,
        val label: String?,
        val isOnline: Boolean,
        val publicKeyX25519: String?,
        val ports: List<Int>,
    )

    data class LogicalServer(
        val id: String,
        val name: String,
        val exitCountry: String,
        val city: String?,
        val tier: Int,
        val features: Int,
        val latitude: Double,
        val longitude: Double,
        val domains: List<ConnectingDomain>,
    )

    data class ApiLocation(
        val ip: String,
        val country: String,
        val latitude: Double,
        val longitude: Double,
    )

    private val client: OkHttpClient by lazy {
        val pins = (DEFAULT_SPKI_PINS + ALTERNATIVE_SPKI_PINS).map { "sha256/$it" }
        val pinner = CertificatePinner.Builder()
            .apply { PROTON_PIN_HOSTS.forEach { host -> pins.forEach { pin -> add(host, pin) } } }
            .build()
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .certificatePinner(pinner)
            .retryOnConnectionFailure(true)
            .build()
    }

    // ------------------------------------------------------------------
    // Auth
    // ------------------------------------------------------------------

    suspend fun getAuthInfo(username: String): AuthInfo = withContext(Dispatchers.IO) {
        val body = JSONObject().put("Username", username).toString()
        val json = post("auth/v4/info", body, authenticated = false)
        val requires2fa = json.has("2FA") && !json.isNull("2FA")
        AuthInfo(
            modulus = json.getString("Modulus"),
            serverEphemeral = json.getString("ServerEphemeral"),
            version = json.getInt("Version"),
            salt = json.getString("Salt"),
            srpSession = json.getString("SRPSession"),
            requiresSecondFactor = requires2fa,
        )
    }

    /**
     * Full SRP login: proof exchange against `auth/v4`, server-proof
     * validation, token capture. If the account has 2FA enabled the result
     * reports it and [completeSecondFactor] must be called with the TOTP.
     */
    suspend fun login(username: String, password: ByteArray): LoginResult =
        withContext(Dispatchers.IO) {
            val info = getAuthInfo(username)
            val proofs = SrpClient.generateProofs(
                username = username,
                password = password,
                version = info.version,
                saltB64 = info.salt,
                signedModulus = info.modulus,
                serverEphemeralB64 = info.serverEphemeral,
            )
            val payload = JSONObject()
            val body = JSONObject()
                .put("Username", username)
                .put("ClientEphemeral", proofs.clientEphemeral)
                .put("ClientProof", proofs.clientProof)
                .put("SRPSession", info.srpSession)
                .put("Payload", payload)
            val json = post("auth/v4", body.toString(), authenticated = false)

            // Validate the server proof (M2) before accepting any tokens.
            val serverProof = json.optString("ServerProof", "")
            if (!constantTimeEquals(serverProof, proofs.expectedServerProof)) {
                throw InvalidServerProofException()
            }

            store.username = username
            store.accessToken = json.getString("AccessToken")
            store.refreshToken = json.getString("RefreshToken")
            store.sessionUid = json.getString("UID")
            captureSessionCookie()

            val requires2fa = json.has("2FA") && !json.isNull("2FA")
            LoginResult(requiresSecondFactor = requires2fa)
        }

    suspend fun completeSecondFactor(totpCode: String): Unit = withContext(Dispatchers.IO) {
        val body = JSONObject().put("TwoFactorCode", totpCode.trim()).toString()
        post("auth/v4/2fa", body, authenticated = true)
        Unit
    }

    suspend fun logout(): Unit = withContext(Dispatchers.IO) {
        runCatching { requestBuilder("auth/v4", authenticated = true).delete().let { execute(it) } }
        store.clearSession()
        Unit
    }

    // ------------------------------------------------------------------
    // VPN endpoints
    // ------------------------------------------------------------------

    suspend fun getLogicals(): List<LogicalServer> = withContext(Dispatchers.IO) {
        val json = get("vpn/v2/logicals", authenticated = true)
        val array = json.getJSONArray("LogicalServers")
        buildList {
            for (i in 0 until array.length()) {
                val s = array.getJSONObject(i)
                val domains = s.optJSONArray("Servers")?.let { arr ->
                    buildList {
                        for (j in 0 until arr.length()) {
                            val d = arr.getJSONObject(j)
                            val perProtocol = d.optJSONObject("EntryPerProtocol")
                            val ports = perProtocol?.optJSONObject("wireguard")
                                ?.optJSONArray("Ports")
                                ?.let { p -> (0 until p.length()).map { p.getInt(it) } }
                                ?: emptyList()
                            add(
                                ConnectingDomain(
                                    entryIp = d.optString("EntryIP").ifEmpty { null },
                                    domain = d.getString("Domain"),
                                    label = d.optString("Label").ifEmpty { null },
                                    isOnline = d.optInt("Status", 1) == 1,
                                    publicKeyX25519 = d.optString("X25519PublicKey").ifEmpty { null },
                                    ports = ports,
                                )
                            )
                        }
                    }
                } ?: emptyList()
                val exitLoc = s.optJSONObject("ExitLocation")
                add(
                    LogicalServer(
                        id = s.getString("ID"),
                        name = s.getString("Name"),
                        exitCountry = s.getString("ExitCountry"),
                        city = s.optString("City").ifEmpty { null },
                        tier = s.optInt("Tier", 0),
                        features = s.optInt("Features", 0),
                        latitude = exitLoc?.optDouble("Latitude") ?: 0.0,
                        longitude = exitLoc?.optDouble("Longitude") ?: 0.0,
                        domains = domains.filter { it.isOnline && it.publicKeyX25519 != null },
                    )
                )
            }
        }
    }

    /** POST vpn/v1/certificate with the Ed25519 public key (PEM). */
    suspend fun fetchCertificate(publicKeyPem: String): Pair<String, Long> =
        withContext(Dispatchers.IO) {
            val body = JSONObject().put("PublicKey", publicKeyPem).toString()
            val json = post("vpn/v1/certificate", body, authenticated = true)
            val cert = json.getString("Certificate")
            val expiresAt = json.optLong("ExpirationTime", 0L) * 1000
            cert to expiresAt
        }

    suspend fun getLocation(): ApiLocation = withContext(Dispatchers.IO) {
        val json = get("vpn/v1/location", authenticated = true)
        ApiLocation(
            ip = json.optString("IP", ""),
            country = json.optString("Country", ""),
            latitude = json.optDouble("Lat", 0.0),
            longitude = json.optDouble("Long", 0.0),
        )
    }

    // ------------------------------------------------------------------
    // HTTP plumbing
    // ------------------------------------------------------------------

    private fun requestBuilder(path: String, authenticated: Boolean): Request.Builder {
        val builder = Request.Builder()
            .url("$BASE_URL/$path")
            .header("x-pm-appversion", APP_VERSION_HEADER)
            .header("x-pm-locale", Locale.getDefault().language)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/vnd.protonmail.v1+json")
        if (authenticated) {
            store.sessionUid?.let { builder.header("x-pm-uid", it) }
            store.accessToken?.let { builder.header("Authorization", "Bearer $it") }
            store.cookieHeader()?.let { builder.header("Cookie", it) }
        }
        return builder
    }

    private fun post(path: String, jsonBody: String, authenticated: Boolean): JSONObject {
        val request = requestBuilder(path, authenticated)
            .post(jsonBody.toRequestBody(JSON_MEDIA))
            .build()
        return execute(request)
    }

    private fun get(path: String, authenticated: Boolean): JSONObject {
        return execute(requestBuilder(path, authenticated).get().build())
    }

    private fun execute(request: Request): JSONObject {
        client.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            val json = runCatching { JSONObject(text) }.getOrElse {
                throw ApiException(response.code, "Unparseable response (HTTP ${response.code})")
            }
            if (!response.isSuccessful) {
                val code = json.optInt("Code", response.code)
                val error = json.optString("Error", json.optString("Detail", ""))
                throw ApiException(code, "HTTP ${response.code}: $error")
            }
            // Proton uses Code:1000 for success when present.
            val code = json.optInt("Code", -1)
            if (code != -1 && code != CODE_OK) {
                throw ApiException(code, json.optString("Error", "Proton error $code"))
            }
            captureSessionCookie(response.headers("Set-Cookie"))
            return json
        }
    }

    private fun captureSessionCookie(explicit: List<String>? = null) {
        val headers = explicit
        if (headers != null) {
            for (header in headers) {
                val pair = header.substringBefore(';')
                val name = pair.substringBefore('=')
                val value = pair.substringAfter('=')
                when (name) {
                    "Session-Id" -> if (value.isNotBlank()) store.sessionIdCookie = value
                }
            }
        }
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
        return diff == 0
    }

    companion object {
        const val BASE_URL = "https://api.proton.me"
        private const val CODE_OK = 1000
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        // Official client headers (ProtonVPN android-app / protoncore).
        const val APP_VERSION_HEADER = "android-vpn@0.1.0"
        val USER_AGENT: String =
            String.format(Locale.US, "ProtonVPN/0.1.0 (Android %s; %s %s)",
                Build.VERSION.RELEASE, Build.BRAND, Build.MODEL)

        /** SPKI pins copied from protoncore `di/Constants.kt` (GPL-3.0). */
        private val DEFAULT_SPKI_PINS = arrayOf(
            "drtmcR2kFkM8qJClsuWgUzxgBkePfRCkRpqUesyDmeE=",
            "YRGlaY0jyJ4Jw2/4M8FIftwbDIQfh8Sdro96CeEel54=",
            "AfMENBVvOS8MnISprtvyPsjKlPooqh8nMB/pvCrpJpw=",
            "CT56BhOTmj5ZIPgb/xD5mH8rY3BLo/MlhP7oPyJUEDo=",
            "35Dx28/uzN3LeltkCBQ8RHK0tlNSa2kCpCRGNp34Gxc=",
            "qYIukVc63DEITct8sFT7ebIq5qsWmuscaIKeJx+5J5A=",
        )
        private val ALTERNATIVE_SPKI_PINS = arrayOf(
            "EU6TS9MO0L/GsDHvVc9D5fChYLNy5JdGYpJw0ccgetM=",
            "iKPIHPnDNqdkvOnTClQ8zQAIKG0XavaPkcEo0LBAABA=",
            "MSlVrBCdL0hKyczvgYVSRNm88RicyY04Q2y5qrBt0xA=",
            "C2UxW0T1Ckl9s+8cXfjXxlEqwAfPM4HiW2y3UdtBeCw=",
        )
        private val PROTON_PIN_HOSTS = arrayOf(
            "api.proton.me",
            "*.proton.me",
            "api.protonvpn.com",
        )

        /** Feature bit for IPv6-capable servers (LogicalServer.Features). */
        const val FEATURE_IPV6 = 16
    }
}
