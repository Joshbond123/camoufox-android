package com.camoufox.browser.fingerprint

import android.content.Context
import android.content.SharedPreferences
import android.os.Build

/**
 * User-facing fingerprint configuration.
 *
 * Camoufox fixes an identity for the life of a browser process; this app follows
 * the same rule. Changes here are applied the next time the Gecko engine starts
 * (the UI offers an engine restart), so the values a page observes can never be
 * a half-applied mixture of two identities.
 */
class FingerprintSettings(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("camoufox_fingerprint", Context.MODE_PRIVATE)

    /** Master switch for the Camoufox-derived protection layer. */
    var protectionEnabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, true)
        set(value) = edit { putBoolean(KEY_ENABLED, value) }

    /**
     * Identity mode. DEVICE reports the real Android device (coherent, and what
     * a stock Firefox on this phone reports); DESKTOP applies a drawn desktop
     * Firefox identity through native overrides plus the Camoufox JS layer.
     */
    var identityMode: IdentityMode
        get() = runCatching {
            IdentityMode.valueOf(prefs.getString(KEY_IDENTITY, IdentityMode.DEVICE.name)!!)
        }.getOrDefault(IdentityMode.DEVICE)
        set(value) = edit { putString(KEY_IDENTITY, value.name) }

    /** Which desktop preset to use when [identityMode] is DESKTOP. */
    var desktopPreset: DesktopPreset
        get() = runCatching {
            DesktopPreset.valueOf(prefs.getString(KEY_PRESET, DesktopPreset.WINDOWS.name)!!)
        }.getOrDefault(DesktopPreset.WINDOWS)
        set(value) = edit { putString(KEY_PRESET, value.name) }

    /** Spoof timezone/locale from the VPN exit country when connected. */
    var followVpnLocation: Boolean
        get() = prefs.getBoolean(KEY_FOLLOW_VPN, true)
        set(value) = edit { putBoolean(KEY_FOLLOW_VPN, value) }

    /** WebRTC: allow (hardened), or block entirely (Camoufox block_webrtc). */
    var webrtcPolicy: WebrtcPolicy
        get() = runCatching {
            WebrtcPolicy.valueOf(prefs.getString(KEY_WEBRTC, WebrtcPolicy.HARDENED.name)!!)
        }.getOrDefault(WebrtcPolicy.HARDENED)
        set(value) = edit { putString(KEY_WEBRTC, value.name) }

    /** Apply Firefox's ETP fingerprinting protection on top (see docs). */
    var stockFingerprintingProtection: Boolean
        get() = prefs.getBoolean(KEY_ETP_FP, false)
        set(value) = edit { putBoolean(KEY_ETP_FP, value) }

    /** Block WebRTC local-network candidates (LAN leak hardening). */
    var blockLocalNetworkWebrtc: Boolean
        get() = prefs.getBoolean(KEY_WEBRTC_LAN, true)
        set(value) = edit { putBoolean(KEY_WEBRTC_LAN, value) }

    /** Persist these choices into the autoconfig file at engine start. */
    fun snapshot(): ConfigSnapshot = ConfigSnapshot(
        protectionEnabled = protectionEnabled,
        identityMode = identityMode,
        desktopPreset = desktopPreset,
        followVpnLocation = followVpnLocation,
        webrtcPolicy = webrtcPolicy,
        stockFingerprintingProtection = stockFingerprintingProtection,
        blockLocalNetworkWebrtc = blockLocalNetworkWebrtc,
    )

    private inline fun edit(block: SharedPreferences.Editor.() -> Unit) {
        prefs.edit().apply { block() }.apply()
    }

    enum class IdentityMode { DEVICE, DESKTOP }

    enum class DesktopPreset { WINDOWS, MACOS, LINUX }

    enum class WebrtcPolicy { HARDENED, DISABLED }

    data class ConfigSnapshot(
        val protectionEnabled: Boolean,
        val identityMode: IdentityMode,
        val desktopPreset: DesktopPreset,
        val followVpnLocation: Boolean,
        val webrtcPolicy: WebrtcPolicy,
        val stockFingerprintingProtection: Boolean,
        val blockLocalNetworkWebrtc: Boolean,
    )

    companion object {
        private const val KEY_ENABLED = "enabled"
        private const val KEY_IDENTITY = "identity_mode"
        private const val KEY_PRESET = "desktop_preset"
        private const val KEY_FOLLOW_VPN = "follow_vpn_location"
        private const val KEY_WEBRTC = "webrtc_policy"
        private const val KEY_ETP_FP = "etp_fingerprinting"
        private const val KEY_WEBRTC_LAN = "webrtc_block_lan"

        /** Coherent values for this physical device (Android + Gecko). */
        fun deviceUserAgent(): String {
            val release = Build.VERSION.RELEASE ?: "14"
            val version = ENGINE_FIREFOX_VERSION
            return "Mozilla/5.0 (Android $release; Mobile; rv:$version.0) Gecko/$version.0 Firefox/$version.0"
        }

        const val ENGINE_FIREFOX_VERSION = "159"
    }
}
