package com.camoufox.browser

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.camoufox.browser.data.BrowserDatabase
import com.camoufox.browser.engine.BrowserEngine
import com.camoufox.browser.engine.DownloadHandler
import com.camoufox.browser.engine.SessionStore
import com.camoufox.browser.engine.TabManager
import com.camoufox.browser.fingerprint.FingerprintSettings
import com.camoufox.browser.vpn.VpnController

/**
 * Application root. Owns the singletons that must outlive any activity:
 * the Gecko engine, the local database, tab management and the VPN
 * controller.
 */
class CamoufoxApp : Application() {

    lateinit var database: BrowserDatabase
        private set
    lateinit var engine: BrowserEngine
        private set
    lateinit var fingerprintSettings: FingerprintSettings
        private set
    lateinit var vpn: VpnController
        private set
    lateinit var sessionStore: SessionStore
        private set
    lateinit var downloadHandler: DownloadHandler
        private set
    lateinit var tabManager: TabManager
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        createNotificationChannels()
        fingerprintSettings = FingerprintSettings(this)
        database = BrowserDatabase(this)
        sessionStore = SessionStore(this)
        downloadHandler = DownloadHandler(this, database)
        vpn = VpnController(this)
        engine = BrowserEngine(this, fingerprintSettings)
        tabManager = TabManager(this, fingerprintSettings)
        engine.initialize()
    }

    override fun onTerminate() {
        engine.shutdown()
        super.onTerminate()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_VPN,
                getString(R.string.vpn_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = getString(R.string.vpn_channel_desc) }
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_DOWNLOADS,
                getString(R.string.download_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = getString(R.string.download_channel_desc) }
        )
    }

    companion object {
        const val CHANNEL_VPN = "vpn"
        const val CHANNEL_DOWNLOADS = "downloads"

        @Volatile
        lateinit var instance: CamoufoxApp
            private set
    }
}
