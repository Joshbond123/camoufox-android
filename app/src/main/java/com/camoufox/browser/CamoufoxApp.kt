package com.camoufox.browser

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import android.util.Log
import com.camoufox.browser.data.BrowserDatabase
import com.camoufox.browser.engine.BrowserEngine
import com.camoufox.browser.engine.DownloadHandler
import com.camoufox.browser.engine.SessionStore
import com.camoufox.browser.engine.TabManager
import com.camoufox.browser.fingerprint.FingerprintSettings
import com.camoufox.browser.privacy.PrivacyTunnelController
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

    /** Built-in privacy tunnels (Tor / WARP / Tor over WARP). */
    val privacy: PrivacyTunnelController by lazy { PrivacyTunnelController(this) }

    lateinit var sessionStore: SessionStore
        private set
    lateinit var downloadHandler: DownloadHandler
        private set
    lateinit var tabManager: TabManager
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        if (!isMainProcess()) {
            // GeckoView forks its own helper processes into this package
            // (:crashhelper, :sandboxed_tab_*), and they run this
            // Application too. Booting a second main-type GeckoRuntime in
            // there makes nsProfileLock::LockWithFcntl fail against the
            // real main process, and Gecko's Android unlocker
            // (ProfileUnlockerAndroid::Unlock, toolkit/profile/) then
            // SIGKILLs the main process — the silent ~7s instrumented-test
            // deaths. Nothing in this class is needed outside main.
            return
        }
        createNotificationChannels()
        fingerprintSettings = FingerprintSettings(this)
        database = BrowserDatabase(this)
        sessionStore = SessionStore(this)
        downloadHandler = DownloadHandler(this, database)
        vpn = VpnController(this)
        // If Tor's real SOCKS port differs from the persisted one (the
        // listener moved because 9050 was taken), restart the engine once
        // so the browser proxy points at the actual port. The engine below
        // reads the persisted mode when writing its startup prefs, so even
        // while the tunnel is still coming up the browser is configured
        // fail-closed (proxy set, never a silent direct fallback).
        privacy.onSocksPortCorrected = { port ->
            Log.i(TAG, "Tor SOCKS port corrected to $port — restarting engine")
            if (this::engine.isInitialized && engine.isInitialized) {
                runCatching { engine.restart() }
                    .onFailure { Log.w(TAG, "engine restart after port correction failed", it) }
            }
        }
        // NOTE: the persisted-mode tunnel restore itself starts from
        // MainActivity.onResume — a VpnService/TorService start needs the
        // app to be in the foreground, which Application.onCreate is not
        // guaranteed to be. The engine still reads the persisted mode
        // synchronously below, so startup stays fail-closed either way.
        engine = BrowserEngine(this, fingerprintSettings)
        tabManager = TabManager(this, fingerprintSettings)
        engine.initialize()
    }

    override fun onTerminate() {
        if (this::engine.isInitialized) {
            engine.shutdown()
        }
        super.onTerminate()
    }

    /**
     * True when running in the package's main process. Gecko's helper
     * processes share this Application class but must never boot the
     * engine (see onCreate).
     */
    private fun isMainProcess(): Boolean {
        val name = runCatching {
            java.io.RandomAccessFile("/proc/self/cmdline", "r").use { file ->
                val buf = ByteArray(512)
                val read = file.read(buf)
                if (read <= 0) "" else String(buf, 0, read).substringBefore('\u0000')
            }
        }.getOrDefault("")
        // Fail open: if cmdline is unreadable, keep historical behavior.
        return name.isEmpty() || name == packageName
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
        private const val TAG = "CamoufoxApp"
        const val CHANNEL_VPN = "vpn"
        const val CHANNEL_DOWNLOADS = "downloads"

        @Volatile
        lateinit var instance: CamoufoxApp
            private set
    }
}
