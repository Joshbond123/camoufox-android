package com.camoufox.browser.vpn

import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import com.wireguard.config.Interface
import com.wireguard.config.Peer

/**
 * WireGuard tunnel handle plus the Proton tunnel configuration builder.
 *
 * Configuration values (client/server tunnel addresses, local DNS endpoints,
 * keepalive) are the official ProtonVPN constants:
 *   VPN_CLIENT_IP = 10.2.0.2, VPN_SERVER_IP = 10.2.0.1,
 *   VPN_CLIENT_IP_V6 = 2a07:b944::2:2, VPN_SERVER_IP_V6 = 2a07:b944::2:1
 * from com.protonvpn.android.utils.Constants.
 */
class WgTunnel(private var tunnelName: String) : Tunnel {

    @Volatile
    var config: Config? = null
        internal set

    @Volatile
    private var state: Tunnel.State = Tunnel.State.DOWN

    override fun getName(): String = tunnelName

    override fun onStateChange(newState: Tunnel.State) {
        state = newState
    }

    fun currentState(): Tunnel.State = state

    companion object {
        const val TUNNEL_NAME = "camoufox"

        // Proton constants (see class kdoc).
        const val CLIENT_IPV4 = "10.2.0.2"
        const val SERVER_IPV4 = "10.2.0.1"
        const val CLIENT_IPV6 = "2a07:b944::2:2"
        const val SERVER_IPV6 = "2a07:b944::2:1"
        const val MTU = 1420

        /**
         * Build the full-tunnel Proton WireGuard config.
         *
         * Allowed IPs always include ::/0: with no v6 egress inside the
         * tunnel the packets are dropped instead of leaking over the
         * physical interface (fail-closed IPv6 leak protection).
         */
        fun buildConfig(
            serverPublicKeyX25519: String,
            entryIp: String,
            port: Int,
            clientPrivateKeyX25519: String,
            ipv6Enabled: Boolean = true,
        ): Config {
            val addresses = if (ipv6Enabled) {
                "$CLIENT_IPV4/32, $CLIENT_IPV6/128"
            } else {
                "$CLIENT_IPV4/32"
            }
            val dns = if (ipv6Enabled) {
                "$SERVER_IPV4,$SERVER_IPV6"
            } else {
                SERVER_IPV4
            }

            val peer = Peer.Builder()
                .parsePublicKey(serverPublicKeyX25519)
                .parseEndpoint("$entryIp:$port")
                .parseAllowedIPs("0.0.0.0/0, ::/0")
                // Keepalive forces the handshake even when idle, matching the
                // official app's fix for devices that stay in "connecting".
                .setPersistentKeepalive(60)
                .build()

            val iface = Interface.Builder()
                .parseAddresses(addresses)
                .parseDnsServers(dns)
                .parsePrivateKey(clientPrivateKeyX25519)
                .parseMtu(MTU.toString())
                .build()

            return Config.Builder()
                .addPeer(peer)
                .setInterface(iface)
                .build()
        }

        /** Default WireGuard MTU used by the official Cloudflare WARP app. */
        const val WARP_MTU = 1280

        /**
         * Build the full-tunnel Cloudflare WARP WireGuard config from the
         * anonymous enrolment response (see WarpClient). Same fail-closed
         * IPv6 rule as [buildConfig]: ::/0 always present so v6 traffic is
         * carried (or dropped) inside the tunnel, never leaked outside it.
         */
        fun buildWarpConfig(
            serverPublicKey: String,
            endpoint: String,
            clientPrivateKey: String,
            addressV4: String,
            addressV6: String,
            dnsServers: List<String>,
            mtu: Int = WARP_MTU,
        ): Config {
            val peer = Peer.Builder()
                .parsePublicKey(serverPublicKey)
                .parseEndpoint(endpoint)
                .parseAllowedIPs("0.0.0.0/0, ::/0")
                .setPersistentKeepalive(25)
                .build()

            val iface = Interface.Builder()
                .parseAddresses(withPrefix(addressV4, 32) + ", " + withPrefix(addressV6, 128))
                .parseDnsServers(dnsServers.joinToString(","))
                .parsePrivateKey(clientPrivateKey)
                .parseMtu(mtu.toString())
                .build()

            return Config.Builder()
                .addPeer(peer)
                .setInterface(iface)
                .build()
        }

        /** Ensure an address carries its CIDR suffix (the API returns bare IPs). */
        private fun withPrefix(address: String, prefix: Int): String =
            if (address.contains('/')) address else "$address/$prefix"
    }
}
