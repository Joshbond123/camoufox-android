package com.camoufox.browser.engine

import android.content.Context
import android.util.Log
import com.camoufox.browser.fingerprint.EnginePrefs
import com.camoufox.browser.fingerprint.FingerprintSettings
import com.camoufox.browser.fingerprint.IdentityPresets
import com.camoufox.browser.vpn.VpnLocation
import org.mozilla.geckoview.GeckoPreferenceController
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.WebExtension
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Owns the single [GeckoRuntime] for the process.
 *
 * The runtime is created once with the Camoufox-derived startup prefs
 * (see [EnginePrefs]); fingerprint identity changes therefore require an
 * engine restart, matching Camoufox's own "identity is fixed for the life
 * of the process" rule.
 */
class BrowserEngine(
    private val context: Context,
    private val fingerprint: FingerprintSettings,
) {
    @Volatile
    var runtime: GeckoRuntime? = null
        private set

    private val initializing = AtomicBoolean(false)

    @Volatile
    var vpnLocation: VpnLocation? = null

    val isInitialized: Boolean get() = runtime != null

    fun initialize() {
        if (runtime != null) return
        if (!initializing.compareAndSet(false, true)) return
        try {
            val snapshot = fingerprint.snapshot()
            val cfgFile = EnginePrefs.writeConfigFile(
                context = context,
                snapshot = snapshot,
                vpnLocation = vpnLocation,
                timezoneOverride = resolveTimezone(snapshot),
                localeTags = resolveLocaleTags(snapshot),
            )

            val builder = GeckoRuntimeSettings.Builder()
                // Explicit path: never fall back to the debug-app YAML in /data/local/tmp.
                .configFilePath(cfgFile.absolutePath)
                .aboutConfigEnabled(true)
                .javaScriptEnabled(true)
                // No remote debugging: a listening DevTools socket is a device-wide
                // attack surface and would contradict the privacy posture.
                .remoteDebuggingEnabled(false)
                .consoleOutput(false)

            if (snapshot.protectionEnabled) {
                builder.globalPrivacyControlEnabled(true)
            }

            val rt = GeckoRuntime.create(context, builder.build())

            // Live (restart-free) toggles.
            rt.settings.setFingerprintingProtection(snapshot.stockFingerprintingProtection)
            if (snapshot.protectionEnabled) {
                rt.settings.setGlobalPrivacyControl(true)
            }

            installStealthExtension(rt)
            rt.warmUp()
            runtime = rt
            verifyStartupPrefs(rt)
            Log.i(TAG, "Gecko engine started (Firefox ${FingerprintSettings.ENGINE_FIREFOX_VERSION}, prefs: ${cfgFile.name})")
        } finally {
            initializing.set(false)
        }
    }

    fun shutdown() {
        val rt = runtime ?: return
        runtime = null
        runCatching { rt.shutdown() }
    }

    fun requireRuntime(): GeckoRuntime =
        runtime ?: error("BrowserEngine not initialized")

    /**
     * Restarts the engine so a new fingerprint configuration takes effect.
     * Open tabs must be closed by the caller first.
     */
    fun restart() {
        shutdown()
        initialize()
    }

    /** Applies locale changes without a restart (GeckoView pushes them live). */
    fun applyLocales(tags: List<String>?) {
        val rt = runtime ?: return
        runCatching {
            if (tags.isNullOrEmpty()) {
                rt.settings.setLocales(null)
            } else {
                rt.settings.setLocales(tags.toTypedArray())
            }
        }
    }

    private fun installStealthExtension(rt: GeckoRuntime) {
        rt.webExtensionController
            .ensureBuiltIn(
                "resource://android/assets/extensions/camoufox-stealth/",
                STEALTH_EXTENSION_ID,
            )
            .accept(
                { ext: WebExtension? ->
                    Log.i(TAG, "Camoufox stealth extension ready: ${ext?.id}")
                    extensionReady = true
                },
                { e: Throwable? ->
                    Log.e(TAG, "Stealth extension install failed", e)
                    extensionReady = false
                },
            )
    }

    /**
     * Reads the startup prefs back through GeckoView's official preference
     * API, so the privacy dashboard can report verified state instead of
     * assumed state.
     */
    private fun verifyStartupPrefs(rt: GeckoRuntime) {
        GeckoPreferenceController.getGeckoPrefs(
            listOf(
                EnginePrefs.MARKER_PREF,
                "media.peerconnection.ice.obfuscate_host_addresses",
                "network.proxy.type",
                "network.proxy.socks_remote_dns",
                "media.peerconnection.enabled",
            )
        ).accept(
            { list ->
                val marker = list?.firstOrNull { it.pref == EnginePrefs.MARKER_PREF }
                val proxyType = list?.firstOrNull { it.pref == "network.proxy.type" }?.value
                val socksDns = list?.firstOrNull { it.pref == "network.proxy.socks_remote_dns" }?.value
                val webrtc = list?.firstOrNull { it.pref == "media.peerconnection.enabled" }?.value
                Log.i(
                    TAG,
                    "Engine pref marker=${marker?.value} (expected ${EnginePrefs.MARKER_VALUE}) " +
                        "proxyType=$proxyType socksRemoteDns=$socksDns peerconnection=$webrtc",
                )
                prefsVerified = marker?.value?.toString() == EnginePrefs.MARKER_VALUE
            },
            { e -> Log.w(TAG, "Pref verification failed", e) },
        )
        // Reference to rt kept for API symmetry with future live queries.
        rt.settings
    }

    private fun resolveTimezone(snapshot: FingerprintSettings.ConfigSnapshot): String? {
        if (!snapshot.protectionEnabled) return null
        if (snapshot.identityMode == FingerprintSettings.IdentityMode.DESKTOP) {
            // Desktop identities ship a coherent IANA zone; the VPN may override
            // it below when follow-vpn is on (the IP's country must agree).
            if (snapshot.followVpnLocation) {
                vpnLocation?.timezone?.let { return it }
            }
            return IdentityPresets.forPreset(snapshot.desktopPreset).timezone
        }
        return if (snapshot.followVpnLocation) vpnLocation?.timezone else null
    }

    private fun resolveLocaleTags(snapshot: FingerprintSettings.ConfigSnapshot): List<String>? {
        if (!snapshot.protectionEnabled) return null
        if (snapshot.followVpnLocation) {
            vpnLocation?.countryCode?.let { country ->
                val tag = localeTagForCountry(country) ?: return@let
                return listOf(tag)
            }
        }
        if (snapshot.identityMode == FingerprintSettings.IdentityMode.DESKTOP) {
            return IdentityPresets.forPreset(snapshot.desktopPreset).languages
        }
        return null
    }

    private fun localeTagForCountry(country: String): String? = when (country.uppercase()) {
        "US" -> "en-US"; "GB" -> "en-GB"; "NG" -> "en-NG"; "CA" -> "en-CA"
        "DE" -> "de-DE"; "FR" -> "fr-FR"; "ES" -> "es-ES"; "IT" -> "it-IT"
        "NL" -> "nl-NL"; "SE" -> "sv-SE"; "NO" -> "nb-NO"; "FI" -> "fi-FI"
        "DK" -> "da-DK"; "PL" -> "pl-PL"; "BR" -> "pt-BR"; "PT" -> "pt-PT"
        "JP" -> "ja-JP"; "KR" -> "ko-KR"; "CN" -> "zh-CN"; "TW" -> "zh-TW"
        "RU" -> "ru-RU"; "TR" -> "tr-TR"; "IN" -> "hi-IN"; "MX" -> "es-MX"
        "AR" -> "es-AR"; "CH" -> "de-CH"; "AT" -> "de-AT"; "IE" -> "en-IE"
        "AU" -> "en-AU"; "NZ" -> "en-NZ"; "ZA" -> "en-ZA"; "EG" -> "ar-EG"
        "SA" -> "ar-SA"; "AE" -> "ar-AE"; "IL" -> "he-IL"; "GR" -> "el-GR"
        "CZ" -> "cs-CZ"; "RO" -> "ro-RO"; "HU" -> "hu-HU"; "UA" -> "uk-UA"
        else -> null
    }

    companion object {
        private const val TAG = "CamoufoxEngine"
        const val STEALTH_EXTENSION_ID = "camoufox-stealth@camoufox.browser"

        @Volatile
        var prefsVerified: Boolean = false
            private set

        /** True once the bundled stealth extension reports installed+active. */
        @Volatile
        var extensionReady: Boolean = false
            private set
    }
}
