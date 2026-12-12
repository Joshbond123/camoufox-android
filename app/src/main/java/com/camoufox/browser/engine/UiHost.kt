package com.camoufox.browser.engine

import org.mozilla.geckoview.GeckoSession

/**
 * Implemented by the activity: everything that needs a real Android UI
 * (dialogs, runtime permission requests, the SAF picker) is routed here so
 * the engine layer never touches an Activity directly.
 */
interface UiHost {
    /** Ask Android for runtime permissions on behalf of a site. */
    fun requestAndroidPermissions(permissions: Array<String>, callback: GeckoSession.PermissionDelegate.Callback)

    /** Launch the SAF picker for a file input. */
    fun launchFilePicker(request: PendingFilePicker)

    /** Launch the device camera for `<input capture>`; null result = cancelled. */
    fun launchCamera(onResult: (android.net.Uri?) -> Unit)

    fun showAlertDialog(title: String, message: String, onResult: (Boolean) -> Unit)

    fun showTextDialog(title: String, message: String, defaultValue: String, onResult: (String?) -> Unit)

    fun showButtonDialog(
        title: String,
        message: String,
        positive: String,
        negative: String,
        onResult: (Boolean) -> Unit,
    )

    fun showAuthDialog(title: String, message: String, onResult: (Pair<String, String>?) -> Unit)

    fun showConfirmDialog(title: String, message: String, onResult: (Boolean) -> Unit)
}
