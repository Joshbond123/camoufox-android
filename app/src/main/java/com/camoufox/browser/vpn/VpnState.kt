package com.camoufox.browser.vpn

/**
 * VPN connection state. Only states that are actually observed from the
 * WireGuard backend / service are reported — nothing is assumed active.
 */
sealed class VpnState {
    data object Disconnected : VpnState()

    /** Preparing keys/certificate/server list. */
    data class Connecting(val phase: String) : VpnState()

    /**
     * The WireGuard tunnel reported UP from GoBackend. [exitIp] is filled
     * after a successful `vpn/v1/location` check through the tunnel.
     */
    data class Connected(
        val serverName: String,
        val country: String,
        val city: String?,
        val exitIp: String?,
        val location: VpnLocation?,
    ) : VpnState()

    data object Disconnecting : VpnState()

    data class Failed(val reason: String) : VpnState()
}
