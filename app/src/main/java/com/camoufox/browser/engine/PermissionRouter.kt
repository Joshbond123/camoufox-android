package com.camoufox.browser.engine

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log
import androidx.core.content.ContextCompat
import com.camoufox.browser.data.BrowserDatabase
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession

/**
 * Website permission handling: Android runtime permissions (camera, mic,
 * location), Gecko content permissions (notifications, storage, autoplay,
 * local-network access...) and getUserMedia source selection.
 *
 * Every decision is persisted per origin so the settings screen can list and
 * revoke it, matching Camoufox's `permissions.isolateBy.userContext` posture
 * of not letting one site inherit another's grants.
 */
class PermissionRouter(
    private val database: BrowserDatabase,
    private val tabManager: TabManager,
) : GeckoSession.PermissionDelegate {

    @Volatile
    var uiHost: UiHost? = null

    override fun onAndroidPermissionsRequest(
        session: GeckoSession,
        permissions: Array<out String>?,
        callback: GeckoSession.PermissionDelegate.Callback,
    ) {
        val host = uiHost
        val tab = tabManager.tabForSession(session)
        val origin = tab?.state?.value?.url?.let { originOf(it) } ?: return callback.reject()
        val requested = permissions.orEmpty()
        val needed = requested.filter { permission ->
            // Only ask for what the site actually needs; a stored denial wins.
            val stored = database.permissionFor(origin, androidPermKey(permission))
            stored != false
        }.toTypedArray()

        if (needed.isEmpty()) return callback.reject()

        if (needed.all { isGranted(it) }) {
            callback.grant()
            return
        }

        if (host == null) return callback.reject()
        host.requestAndroidPermissions(needed, object : GeckoSession.PermissionDelegate.Callback {
            override fun grant() {
                needed.forEach { database.setPermission(origin, androidPermKey(it), true) }
                callback.grant()
            }

            override fun reject() {
                needed.forEach { if (!isGranted(it)) database.setPermission(origin, androidPermKey(it), false) }
                callback.reject()
            }
        })
    }

    override fun onContentPermissionRequest(
        session: GeckoSession,
        permission: GeckoSession.PermissionDelegate.ContentPermission,
    ): GeckoResult<Int> {
        val result = GeckoResult<Int>()
        val origin = originOf(permission.uri ?: "")
        val stored = database.permissionFor(origin, permission.permission)
        if (stored != null) {
            result.complete(
                if (stored) GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW
                else GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY
            )
            return result
        }

        // Permissions Gecko itself can grant without a dialog (partitioned
        // storage etc.) follow the site's existing storage posture; ask only
        // for the ones a user recognises.
        val needsPrompt = permission.permission in PROMPTED_PERMISSIONS
        if (!needsPrompt) {
            result.complete(GeckoSession.PermissionDelegate.ContentPermission.VALUE_PROMPT)
            return result
        }

        val host = uiHost
        if (host == null) {
            result.complete(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
            return result
        }

        host.showAlertDialog(
            title = origin,
            message = permissionLabel(permission.permission),
        ) { allowed ->
            database.setPermission(origin, permission.permission, allowed)
            result.complete(
                if (allowed) GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW
                else GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY
            )
        }
        return result
    }

    override fun onMediaPermissionRequest(
        session: GeckoSession,
        uri: String,
        audioSources: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
        videoSources: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
        callback: GeckoSession.PermissionDelegate.MediaCallback,
    ) {
        val origin = originOf(uri)
        val audioAll = audioSources.orEmpty()
        val videoAll = videoSources.orEmpty()
        val storedAudio = database.permissionFor(origin, KEY_MEDIA_AUDIO)
        val storedVideo = database.permissionFor(origin, KEY_MEDIA_VIDEO)
        val host = uiHost

        fun deliver(allowAudio: Boolean, allowVideo: Boolean) {
            database.setPermission(origin, KEY_MEDIA_AUDIO, allowAudio)
            database.setPermission(origin, KEY_MEDIA_VIDEO, allowVideo)
            val audio = if (allowAudio) audioAll.firstOrNull { it.type == GeckoSession.PermissionDelegate.MediaSource.TYPE_AUDIO } else null
            val video = if (allowVideo) videoAll.firstOrNull { it.type == GeckoSession.PermissionDelegate.MediaSource.TYPE_VIDEO } else null
            when {
                audio != null && video != null -> callback.grant(audio, video)
                audio != null -> callback.grant(audio, null)
                video != null -> callback.grant(null, video)
                else -> callback.reject()
            }
        }

        if (storedAudio != null || storedVideo != null) {
            deliver(storedAudio == true, storedVideo == true)
            return
        }

        if (host == null) return callback.reject()

        val wantsAudio = audioAll.isNotEmpty()
        val wantsVideo = videoAll.isNotEmpty()
        val message = buildList {
            if (wantsAudio) add("use its microphone")
            if (wantsVideo) add("use its camera")
        }.joinToString(" and ").let { "Allow this site to $it?" }

        host.showAlertDialog(origin, message) { allowed ->
            if (allowed) {
                // The Android runtime permissions must also be present.
                val runtimeNeeded = mutableListOf<String>()
                if (wantsAudio && !isGranted(Manifest.permission.RECORD_AUDIO)) {
                    runtimeNeeded += Manifest.permission.RECORD_AUDIO
                }
                if (wantsVideo && !isGranted(Manifest.permission.CAMERA)) {
                    runtimeNeeded += Manifest.permission.CAMERA
                }
                if (runtimeNeeded.isEmpty()) {
                    deliver(wantsAudio, wantsVideo)
                } else {
                    val permissionHost = uiHost
                    if (permissionHost == null) {
                        callback.reject()
                    } else {
                        permissionHost.requestAndroidPermissions(
                            runtimeNeeded.toTypedArray(),
                            object : GeckoSession.PermissionDelegate.Callback {
                                override fun grant() {
                                    deliver(
                                        wantsAudio && isGranted(Manifest.permission.RECORD_AUDIO),
                                        wantsVideo && isGranted(Manifest.permission.CAMERA),
                                    )
                                }

                                override fun reject() {
                                    deliver(
                                        wantsAudio && isGranted(Manifest.permission.RECORD_AUDIO),
                                        wantsVideo && isGranted(Manifest.permission.CAMERA),
                                    )
                                }
                            },
                        )
                    }
                }
            } else {
                deliver(false, false)
            }
        }
    }

    private fun isGranted(permission: String): Boolean = try {
        ContextCompat.checkSelfPermission(appContext, permission) == PackageManager.PERMISSION_GRANTED
    } catch (e: Exception) {
        false
    }

    private lateinit var appContext: android.content.Context

    fun attach(context: android.content.Context) {
        appContext = context.applicationContext
    }

    private fun originOf(url: String): String = try {
        val uri = Uri.parse(url)
        "${uri.scheme}://${uri.host ?: "null"}"
    } catch (e: Exception) {
        url
    }

    private fun androidPermKey(permission: String): Int = when (permission) {
        Manifest.permission.CAMERA -> KEY_ANDROID_CAMERA
        Manifest.permission.RECORD_AUDIO -> KEY_ANDROID_MIC
        Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION ->
            KEY_ANDROID_LOCATION
        else -> permission.hashCode() and 0x7fffffff
    }

    companion object {
        const val KEY_ANDROID_CAMERA = 1001
        const val KEY_ANDROID_MIC = 1002
        const val KEY_ANDROID_LOCATION = 1003
        const val KEY_MEDIA_AUDIO = 1010
        const val KEY_MEDIA_VIDEO = 1011

        private val PROMPTED_PERMISSIONS = setOf(
            GeckoSession.PermissionDelegate.PERMISSION_GEOLOCATION,
            GeckoSession.PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION,
            GeckoSession.PermissionDelegate.PERMISSION_PERSISTENT_STORAGE,
            GeckoSession.PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS,
        )

        fun permissionLabel(permission: Int): String = when (permission) {
            GeckoSession.PermissionDelegate.PERMISSION_GEOLOCATION ->
                "Allow this site to access your location?"
            GeckoSession.PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION ->
                "Allow this site to send you notifications?"
            GeckoSession.PermissionDelegate.PERMISSION_PERSISTENT_STORAGE ->
                "Allow this site to store data on your device?"
            GeckoSession.PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS ->
                "Allow this site to play protected media?"
            GeckoSession.PermissionDelegate.PERMISSION_TRACKING ->
                "Allow this site to track your activity across sites?"
            GeckoSession.PermissionDelegate.PERMISSION_STORAGE_ACCESS ->
                "Allow this site to access data stored by other sites?"
            GeckoSession.PermissionDelegate.PERMISSION_LOCAL_DEVICE_ACCESS ->
                "Allow this site to access local devices?"
            GeckoSession.PermissionDelegate.PERMISSION_LOCAL_NETWORK_ACCESS ->
                "Allow this site to access your local network?"
            else -> "Allow this site this permission?"
        }

        fun permissionName(permission: Int): String = when (permission) {
            GeckoSession.PermissionDelegate.PERMISSION_GEOLOCATION -> "Location"
            GeckoSession.PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION -> "Notifications"
            GeckoSession.PermissionDelegate.PERMISSION_PERSISTENT_STORAGE -> "Persistent storage"
            GeckoSession.PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS -> "Protected media"
            GeckoSession.PermissionDelegate.PERMISSION_TRACKING -> "Tracking"
            GeckoSession.PermissionDelegate.PERMISSION_STORAGE_ACCESS -> "Storage access"
            GeckoSession.PermissionDelegate.PERMISSION_LOCAL_DEVICE_ACCESS -> "Local devices"
            GeckoSession.PermissionDelegate.PERMISSION_LOCAL_NETWORK_ACCESS -> "Local network"
            KEY_ANDROID_CAMERA -> "Camera (Android)"
            KEY_ANDROID_MIC -> "Microphone (Android)"
            KEY_ANDROID_LOCATION -> "Location (Android)"
            KEY_MEDIA_AUDIO -> "Microphone"
            KEY_MEDIA_VIDEO -> "Camera"
            else -> "Permission $permission"
        }
    }
}
