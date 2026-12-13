package com.camoufox.browser.vpn.warp

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * Keystore-backed storage for the anonymous WARP device identity
 * (registration id, bearer token, ephemeral X25519 private key).
 *
 * Same construction as [com.camoufox.browser.vpn.CredentialStore]:
 * AES-256-GCM EncryptedSharedPreferences, keys never leave the Keystore.
 * The identity is not personal data (no account), but it is still kept
 * encrypted so a device compromise cannot replay it.
 */
class WarpIdentityStore(context: Context) {

    private val prefs: SharedPreferences = run {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            "camoufox_warp_identity",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    var identity: WarpClient.Identity?
        get() {
            val id = prefs.getString("device_id", null) ?: return null
            val token = prefs.getString("token", null) ?: return null
            val key = prefs.getString("private_key", null) ?: return null
            return WarpClient.Identity(
                deviceId = id,
                token = token,
                privateKeyB64 = key,
                createdAtMs = prefs.getLong("created_at", 0L),
            )
        }
        set(value) {
            if (value == null) {
                clear()
            } else {
                prefs.edit()
                    .putString("device_id", value.deviceId)
                    .putString("token", value.token)
                    .putString("private_key", value.privateKeyB64)
                    .putLong("created_at", value.createdAtMs)
                    .apply()
            }
        }

    fun clear() {
        prefs.edit().clear().apply()
    }
}
