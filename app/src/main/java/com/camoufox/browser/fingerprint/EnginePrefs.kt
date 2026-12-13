package com.camoufox.browser.fingerprint

import android.content.Context
import com.camoufox.browser.vpn.VpnLocation
import java.io.File

/**
 * Builds the engine startup preference file.
 *
 * This is the Android port of Camoufox's `browser/settings/camoufox.cfg`.
 * On desktop, Camoufox ships those values as an autoconfig file; GeckoView
 * exposes the equivalent official hook — `GeckoRuntimeSettings.configFilePath`
 * points at a YAML file whose `prefs` are merged into Gecko's default branch
 * before the engine starts (GeckoRuntime.init -> DebugConfig -> MOZ_DEFAULT_PREFS),
 * so every pref below is live from the very first page load, exactly like the
 * desktop autoconfig. Desktop-only prefs (GTK/X11 placement, screencapturekit,
 * devtools remote debugging for Playwright) are intentionally not ported;
 * see docs/COMPATIBILITY_MATRIX.md.
 */
object EnginePrefs {

    /** Marker so tests can verify the file was applied. */
    const val MARKER_PREF = "camoufox.android.config.applied"
    const val MARKER_VALUE = "1"

    fun writeConfigFile(
        context: Context,
        snapshot: FingerprintSettings.ConfigSnapshot,
        vpnLocation: VpnLocation?,
        timezoneOverride: String?,
        localeTags: List<String>?,
    ): File {
        val dir = File(context.filesDir, "engine").apply { mkdirs() }
        val file = File(dir, "engine-prefs.yaml")

        val prefs = LinkedHashMap<String, Any>()

        // --- Camoufox functionality -------------------------------------
        // WebRTC IP-leak hardening (daijro/camoufox camoufox.cfg, verbatim
        // semantics): keep the stock two-candidate shape, obfuscate the host
        // candidate with mDNS, never enumerate every interface, and never let
        // UDP bypass a proxy. When the integrated VPN is up the tunnel carries
        // all sockets, so the srflx seen by a STUN server is the exit IP.
        if (snapshot.protectionEnabled) {
            prefs["media.peerconnection.ice.no_host"] = false
            prefs["media.peerconnection.ice.default_address_only"] = true
            prefs["media.peerconnection.ice.proxy_only_if_behind_proxy"] = true
            prefs["media.peerconnection.ice.proxy_only_if_pbmode"] = true
            prefs["media.peerconnection.ice.obfuscate_host_addresses"] = true
            if (snapshot.blockLocalNetworkWebrtc) {
                prefs["media.peerconnection.ice.obfuscate_local_addresses"] = true
            }
        }
        when (snapshot.webrtcPolicy) {
            FingerprintSettings.WebrtcPolicy.DISABLED -> {
                prefs["media.peerconnection.enabled"] = false
                prefs["media.peerconnection.disabled"] = true
            }
            FingerprintSettings.WebrtcPolicy.HARDENED -> Unit
        }

        // Content isolation on, as stock Firefox (camoufox.cfg).
        prefs["fission.autostart"] = true

        // RFP off: Camoufox's rule — stock Firefox does not apply noise, and
        // privacy.resistFingerprinting would contradict the identity layer.
        prefs["privacy.resistFingerprinting"] = false

        // --- Debloat / no background traffic (camoufox.cfg) ---------------
        // Every pref here removes a request Mozilla's servers would otherwise
        // receive, or UI a page cannot see. See the upstream file for the
        // per-pref reasoning; the tribal rule is no-background-traffic.
        val debloat = mapOf(
            // Telemetry & reporting
            "toolkit.telemetry.unified" to false,
            "toolkit.telemetry.enabled" to false,
            "toolkit.telemetry.archive.enabled" to false,
            "toolkit.telemetry.newProfilePing.enabled" to false,
            "toolkit.telemetry.updatePing.enabled" to false,
            "toolkit.telemetry.firstShutdownPing.enabled" to false,
            "toolkit.telemetry.shutdownPingSender.enabled" to false,
            "toolkit.telemetry.bhrPing.enabled" to false,
            "toolkit.telemetry.cachedClientID" to "",
            "toolkit.telemetry.server" to "",
            "toolkit.coverage.enabled" to false,
            "toolkit.coverage.endpoint.base" to "",
            "datareporting.healthreport.uploadEnabled" to false,
            "datareporting.policy.dataSubmissionEnabled" to false,
            "datareporting.policy.dataSubmissionPolicyAccepted" to false,
            "datareporting.policy.dataSubmissionPolicyBypassNotification" to true,
            "app.shield.optoutstudies.enabled" to false,
            "browser.newtabpage.activity-stream.telemetry" to false,
            "breakpad.reportURL" to "",
            "browser.tabs.crashReporting.sendReport" to false,
            "dom.ipc.reportProcessHangs" to false,

            // Normandy / Nimbus / studies
            "app.normandy.api_url" to "",
            "app.normandy.enabled" to false,
            "nimbus.rollouts.enabled" to false,

            // Updates (this app ships its own updates through GitHub Releases)
            "app.update.disabledForTesting" to true,
            "app.update.auto" to false,
            "app.update.service.enabled" to false,
            "app.update.checkInstallTime" to false,

            // Safebrowsing (network probes)
            "browser.safebrowsing.blockedURIs.enabled" to false,
            "browser.safebrowsing.downloads.enabled" to false,
            "browser.safebrowsing.malware.enabled" to false,
            "browser.safebrowsing.phishing.enabled" to false,

            // Connectivity / captive-portal probes
            "network.connectivity-service.enabled" to false,
            "network.captive-portal-service.enabled" to false,
            "captivedetect.canonicalURL" to "",

            // Remote Settings / region / search updates: no network fetches.
            "services.settings.server" to "",
            "browser.region.network.url" to "",
            "browser.search.update" to false,
            "browser.translations.enable" to false,
            "browser.ml.linkPreview.enabled" to false,

            // New tab / activity stream off (no feeds, no requests)
            "browser.newtabpage.enabled" to false,
            "browser.newtabpage.activity-stream.discoverystream.enabled" to false,
            "browser.newtabpage.activity-stream.feeds.topsites" to false,
            "browser.newtabpage.activity-stream.showSponsoredTopSites" to false,
            "browser.newtabpage.activity-stream.showSponsored" to false,
            "browser.newtabpage.activity-stream.feeds.section.highlights" to false,
            "browser.newtabpage.activity-stream.feeds.section.topstories" to false,
            "browser.topsites.useRemoteSetting" to false,
            "browser.topsites.contile.enabled" to false,

            // Firefox Accounts / promo / welcome
            "identity.fxaccounts.enabled" to false,
            "browser.vpn_promo.enabled" to false,
            "browser.aboutwelcome.enabled" to false,
            "startup.homepage_welcome_url" to "about:blank",
            "startup.homepage_welcome_url.additional" to "",
            "startup.homepage_override_url" to "",
            "browser.startup.homepage_override.mstone" to "ignore",
            "browser.uitour.enabled" to false,
            "browser.uitour.url" to "",
            "browser.shell.checkDefaultBrowser" to false,

            // Forms & autofill off (no stored data, no form telemetry)
            "signon.rememberSignons" to false,
            "signon.autofillForms" to false,
            "signon.formlessCapture.enabled" to false,
            "extensions.formautofill.addresses.enabled" to false,
            "extensions.formautofill.creditCards.enabled" to false,
            "extensions.formautofill.addresses.supported" to "off",
            "extensions.formautofill.creditCards.supported" to "off",
            "browser.formfill.enable" to false,

            // Places / thumbnails / discovery
            "browser.places.interactions.enabled" to false,
            "browser.pagethumbnails.capturing_disabled" to true,
            "browser.discovery.enabled" to false,
            "extensions.getAddons.showPane" to false,
            "extensions.htmlaboutaddons.recommendations.enabled" to false,
            "extensions.getAddons.cache.enabled" to false,
            "extensions.blocklist.enabled" to false,
            "extensions.update.enabled" to false,
            "extensions.systemAddon.update.enabled" to false,
            "extensions.systemAddon.update.url" to "",
            "extensions.postDownloadThirdPartyPrompt" to false,
            "extensions.installDistroAddons" to false,

            // Session behaviour (matches camoufox.cfg)
            "browser.sessionstore.max_tabs_undo" to 0,
            "browser.sessionstore.max_windows_undo" to 0,
            "browser.sessionstore.resume_from_crash" to false,
            "browser.sessionstore.max_resumed_crashes" to 0,
            "browser.sessionstore.restore_on_demand" to false,
            "browser.sessionstore.restore_tabs_lazily" to false,
            "browser.sessionstore.privacy_level" to 2,
            "browser.sessionhistory.max_entries" to 50,

            // Warnings off (headless-equivalent UX; unreadable by pages)
            "browser.tabs.warnOnCloseOtherTabs" to false,
            "browser.tabs.warnOnOpen" to false,
            "browser.warnOnQuit" to false,
            "security.notification_enable_delay" to 0,

            // URL bar suggestions off (no suggestion network fetches)
            "browser.urlbar.suggest.history" to false,
            "browser.urlbar.suggest.bookmark" to false,
            "browser.urlbar.suggest.searches" to false,
            "browser.urlbar.suggest.topsites" to false,
            "browser.urlbar.suggest.trending" to false,
            "browser.urlbar.trending.featureGate" to false,

            // Misc debloat
            "reader.parse-on-load.enabled" to false,
            "browser.contentblocking.report.show_mobile_app" to false,
            "browser.contentblocking.report.hide_vpn_banner" to true,
            "privacy.history.custom" to true,
            "browser.bookmarks.max_backups" to 0,
            "browser.preferences.moreFromMozilla" to false,
            "browser.aboutConfig.showWarning" to false,
            "screenshots.browser.component.enabled" to false,
            "devtools.jsonview.enabled" to false,
            "browser.download.panel.shown" to true,
            "permissions.isolateBy.userContext" to true,
            "dom.ipc.processPrelaunch.enabled" to false,
            "geo.provider.testing" to false,
            "security.certerrors.mitm.priming.enabled" to false,
            "toolkit.startup.max_resumed_crashes" to -1,
            "toolkit.shutdown.fastShutdownStage" to 3,
        )
        prefs.putAll(debloat)

        // --- Identity-driven prefs ---------------------------------------
        timezoneOverride?.let { prefs["user.timezone"] = it }
        localeTags?.takeIf { it.isNotEmpty() }?.let {
            prefs["intl.locale.requested"] = it.joinToString(",")
        }
        if (snapshot.protectionEnabled) {
            prefs["privacy.globalprivacycontrol.enabled"] = true
            prefs["privacy.donottrackheader.enabled"] = true
        }

        prefs[MARKER_PREF] = MARKER_VALUE

        // --- Traffic-privacy mode (built-in Tor / WARP) ------------------
        // Tor modes: route the browser through the embedded Tor SOCKS port
        // with remote DNS (no system-resolver query can escape). WARP mode
        // needs no proxy pref — the system TUN carries every socket. Every
        // non-OFF mode also forces WebRTC off: an active UDP path would
        // bypass the SOCKS policy in Tor modes. Delivered as startup prefs;
        // the caller restarts the engine explicitly on mode change.
        val privacyMode = com.camoufox.browser.privacy.PrivacyMode.persisted(context)
        val socksPort = com.camoufox.browser.privacy.PrivacyMode.persistedSocksPort(context)
        val torMode = privacyMode == com.camoufox.browser.privacy.PrivacyMode.TOR ||
            privacyMode == com.camoufox.browser.privacy.PrivacyMode.TOR_OVER_WARP
        prefs["network.proxy.type"] = if (torMode) 1 else 0
        if (torMode) {
            prefs["network.proxy.socks"] = "127.0.0.1"
            prefs["network.proxy.socks_port"] = socksPort
            prefs["network.proxy.socks_version"] = 5
            prefs["network.proxy.socks_remote_dns"] = true
            prefs["network.proxy.no_proxies_on"] = ""
            prefs["network.dns.disablePrefetch"] = true
        }
        if (privacyMode != com.camoufox.browser.privacy.PrivacyMode.OFF) {
            // Belt and braces: the webrtcPolicy above may be HARDENED, but a
            // privacy tunnel must not carry any peer-connection traffic.
            prefs["media.peerconnection.enabled"] = false
            prefs["media.peerconnection.disabled"] = true
        }

        val yaml = buildString {
            appendLine("# Generated by Camoufox Android — engine startup prefs.")
            appendLine("# Port of daijro/camoufox browser/settings/camoufox.cfg for GeckoView.")
            appendLine("prefs:")
            for ((key, value) in prefs) {
                when (value) {
                    is Boolean -> appendLine("  $key: $value")
                    is Int -> appendLine("  $key: $value")
                    is Double -> appendLine("  $key: $value")
                    else -> appendLine("  $key: ${yamlString(value.toString())}")
                }
            }
        }
        file.writeText(yaml)
        return file
    }

    private fun yamlString(value: String): String {
        val escaped = value.replace("\\", "\\\\").replace("\"", "\\\"")
        return "\"$escaped\""
    }
}
