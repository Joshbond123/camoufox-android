package com.camoufox.browser.vpn

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import com.wireguard.android.backend.GoBackend

/**
 * Routes the VpnService start that GoBackend performs towards our own
 * foreground service subclass. This is the exact pattern the official
 * ProtonVPN app uses (WireguardContextWrapper).
 */
class VpnContextWrapper(context: Context) : ContextWrapper(context) {
    override fun startService(serviceIntent: Intent?): ComponentName? {
        val ourIntent = Intent(this, ProtonVpnService::class.java)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            baseContext.startForegroundService(ourIntent)
        } else {
            baseContext.startService(ourIntent)
        }
    }
}
