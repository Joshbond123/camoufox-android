package com.camoufox.browser.vpn

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * Encrypted credential storage backed by Android Keystore
 * (AES-256-GCM via [EncryptedSharedPreferences]).
 *
 * Holds the Proton session (access/refresh tokens, session id), the WireGuard
 * key pair and the VPN certificate. Nothing here is ever written to logs,
 * crash reports or plain SharedPreferences.
 */
class CredentialStore(context: Context) {

    private val prefs: SharedPreferences = run {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            "camoufox_vpn_credentials",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    var username: String?
        get() = prefs.getString("username", null)
        set(value) = edit { putString("username", value) }

    var accessToken: String?
        get() = prefs.getString("access_token", null)
        set(value) = edit { putString("access_token", value) }

    var refreshToken: String?
        get() = prefs.getString("refresh_token", null)
        set(value) = edit { putString("refresh_token", value) }

    /** Proton session UID (sent as `x-pm-uid`). */
    var sessionUid: String?
        get() = prefs.getString("session_uid", null)
        set(value) = edit { putString("session_uid", value) }

    /** Session-Id cookie value (client session identity). */
    var sessionIdCookie: String?
        get() = prefs.getString("session_id_cookie", null)
        set(value) = edit { putString("session_id_cookie", value) }

    /** Ed25519 private key (PKIX PEM) used for the VPN certificate. */
    var privateKeyPem: String?
        get() = prefs.getString("private_key_pem", null)
        set(value) = edit { putString("private_key_pem", value) }

    var certificatePem: String?
        get() = prefs.getString("certificate_pem", null)
        set(value) = edit { putString("certificate_pem", value) }

    /** Base64 X25519 secret derived from [privateKeyPem] (WireGuard key). */
    var x25519Key: String?
        get() = prefs.getString("x25519_key", null)
        set(value) = edit { putString("x25519_key", value) }

    var certificateExpiresAt: Long
        get() = prefs.getLong("certificate_expires_at", 0L)
        set(value) = edit { putLong("certificate_expires_at", value) }

    val isLoggedIn: Boolean
        get() = !accessToken.isNullOrEmpty() && !sessionUid.isNullOrEmpty()

    fun clearSession() {
        edit {
            remove("access_token")
            remove("refresh_token")
            remove("session_uid")
            remove("session_id_cookie")
            remove("certificate_pem")
            remove("certificate_expires_at")
        }
    }

    fun clearAll() {
        prefs.edit().clear().apply()
    }

    /** Cookie header value for authenticated Proton API calls. */
    fun cookieHeader(): String? {
        val parts = buildList {
            accessToken?.let { add("AccessToken=$it") }
            sessionIdCookie?.let { add("Session-Id=$it") }
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString("; ")
    }

    private inline fun edit(block: SharedPreferences.Editor.() -> Unit) {
        prefs.edit().apply { block() }.apply()
    }

    companion object {
        /** Decode helper kept in one place so keys never hit logs. */
        fun decodeBase64(value: String): ByteArray =
            Base64.decode(value, Base64.NO_WRAP)
    }
}
