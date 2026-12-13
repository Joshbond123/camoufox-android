package com.camoufox.browser.privacy

import android.content.Context

/**
 * The app's traffic-privacy modes, layered on top of the browser:
 *
 *  - [OFF]     normal direct connection;
 *  - [TOR]     built-in Tor (embedded libtor + lyrebird obfs4 bridges) used
 *              as a SOCKS5 proxy for the browser only. The ISP sees obfs4
 *              (not the Tor directory protocol), because UseBridges=1 with
 *              only obfs4 bridges is configured;
 *  - [WARP]    Cloudflare's free, account-less WARP tunnel (WireGuard) as a
 *              system-wide VpnService — no registration, anonymous device
 *              enrolment only;
 *  - [TOR_OVER_WARP] Tor running *inside* the WARP tunnel: every Tor TCP
 *              connection (to obfs4 bridges) is carried inside WARP, so the
 *              ISP sees only Cloudflare WARP traffic and never Tor. From the
 *              browser's point of view the stack is Tor first, WARP as the
 *              outer/last hop to the Internet.
 *
 * Only one mode is active at a time; Proton VPN and these modes are mutually
 * exclusive.
 */
enum class PrivacyMode(val id: String, val label: String, val description: String) {
    OFF("off", "Off", "Direct connection"),
    TOR("tor", "Tor (built in)", "Browser over embedded Tor with obfs4 bridges — ISP cannot identify the connection as Tor"),
    WARP("warp", "WARP free VPN", "Cloudflare WARP tunnel — free, no account, anonymous device enrolment"),
    TOR_OVER_WARP("tor_warp", "Tor over WARP", "Built-in Tor carried inside the WARP tunnel — the ISP sees only WARP traffic");

    companion object {
        private const val PREFS = "camoufox_privacy"
        private const val KEY_MODE = "mode"
        private const val KEY_SOCKS_PORT = "socks_port"

        fun fromId(id: String?): PrivacyMode =
            entries.firstOrNull { it.id == id } ?: OFF

        /** Last mode the user chose; restored on the next app start. */
        fun persisted(context: Context): PrivacyMode =
            fromId(prefs(context).getString(KEY_MODE, OFF.id))

        fun persist(context: Context, mode: PrivacyMode) {
            prefs(context).edit().putString(KEY_MODE, mode.id).apply()
        }

        /**
         * The SOCKS port the engine was configured with. Defaults to 9050
         * (TorService's preferred port) until the running Tor reports the
         * actual listener.
         */
        fun persistedSocksPort(context: Context): Int =
            prefs(context).getInt(KEY_SOCKS_PORT, 9050)

        fun persistSocksPort(context: Context, port: Int) {
            prefs(context).edit().putInt(KEY_SOCKS_PORT, port).apply()
        }

        private fun prefs(context: Context) =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }
}
