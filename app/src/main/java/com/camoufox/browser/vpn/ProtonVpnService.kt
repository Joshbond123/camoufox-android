package com.camoufox.browser.vpn

import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.IBinder
import com.camoufox.browser.CamoufoxApp
import com.camoufox.browser.MainActivity
import com.camoufox.browser.R
import com.wireguard.android.backend.GoBackend

/**
 * Foreground WireGuard service.
 *
 * Subclasses the library's [GoBackend.VpnService] exactly like the official
 * ProtonVPN app's WireguardWrapperService: GoBackend binds to this service
 * through [VpnContextWrapper], we only add the foreground notification
 * (required by the system for a long-lived VpnService) and lifecycle
 * reporting.
 */
class ProtonVpnService : GoBackend.VpnService() {

    override fun onCreate() {
        super.onCreate()
        (application as CamoufoxApp).vpn.onServiceCreated(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // The system's own SERVICE_INTERFACE start must NOT go foreground
        // (Android always-on VPN probe); everything else is ours.
        if (intent?.action != VpnService.SERVICE_INTERFACE) {
            startForeground(NOTIFICATION_ID, buildNotification())
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? {
        // SERVICE_INTERFACE binds must reach the library's binder.
        return if (intent?.action == VpnService.SERVICE_INTERFACE) {
            super.onBind(intent)
        } else {
            super.onBind(intent)
        }
    }

    override fun onDestroy() {
        val app = application as CamoufoxApp
        app.vpn.onServiceDestroyed()
        // The same service instance also hosts the WARP tunnel: report the
        // death so the privacy controller can fail-closed or reconnect.
        app.privacy.onServiceDestroyed()
        super.onDestroy()
    }

    fun close() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun buildNotification(): Notification {
        val launchIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            Notification.Builder(this, CamoufoxApp.CHANNEL_VPN)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(getString(R.string.vpn_notification_title))
            .setContentText(getString(R.string.vpn_notification_text))
            .setContentIntent(launchIntent)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val NOTIFICATION_ID = 42
    }
}
