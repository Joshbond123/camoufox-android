package com.camoufox.browser.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import com.camoufox.browser.CamoufoxApp

/**
 * Watches connectivity changes while the VPN is up. When the active
 * network changes (Wi-Fi <-> cellular roam) GoBackend is told to re-evaluate
 * its sockets (`setNetworkAvailable`), which is what keeps WireGuard
 * handshakes alive across network switches in the official app too.
 */
class NetworkChangeReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val app = context.applicationContext as? CamoufoxApp ?: return
        val vpn = app.vpn
        val privacy = app.privacy
        val protonActive = vpn.state.value is VpnState.Connected ||
            vpn.state.value is VpnState.Connecting
        val warpActive = privacy.isWarpActive
        if (!protonActive && !warpActive) return

        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        val network: Network = cm.activeNetwork ?: return
        val caps = cm.getNetworkCapabilities(network) ?: return
        val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        Log.i(TAG, "Network changed, internet=$hasInternet (proton=$protonActive warp=$warpActive)")
        if (protonActive) vpn.onNetworkAvailable(hasInternet)
        if (warpActive) privacy.onNetworkAvailable(hasInternet)
    }

    companion object {
        private const val TAG = "NetChangeReceiver"
    }
}
