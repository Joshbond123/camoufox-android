package com.camoufox.browser.vpn

/**
 * Location facts derived from the Proton VPN exit, used for the
 * Camoufox timezone/locale consistency rules (the identity must agree
 * with the IP's country — daijro/camoufox README, fingerprint table).
 */
data class VpnLocation(
    val countryCode: String?,
    val city: String?,
    val timezone: String?,
    val latitude: Double?,
    val longitude: Double?,
)
