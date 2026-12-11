package com.camoufox.browser.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.camoufox.browser.BrowserViewModel
import com.camoufox.browser.MainActivity
import com.camoufox.browser.Screen

/**
 * Root composable: screen router, native dialogs, permission prompts and
 * snackbars around the browser surface.
 */
@Composable
fun CamoufoxAppUi(
    activity: MainActivity,
    viewModel: BrowserViewModel,
) {
    val screen by viewModel.screen.collectAsState()
    val snackbarMessage by viewModel.snackbar.collectAsState()
    val permission by viewModel.permissionRequests.collectAsState()
    val dialogs by activity.dialogs.collectAsState()
    val filePicker by activity.filePicker.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    BackHandler { viewModel.handleBack() }

    // File picker requests coming from the engine layer.
    LaunchedEffect(filePicker) {
        val request = filePicker ?: return@LaunchedEffect
        activity.launchFilePicker(request)
    }

    // Website permission prompts that need an Android runtime permission.
    LaunchedEffect(permission) {
        val request = permission ?: return@LaunchedEffect
        val needed = androidPermissionsFor(request.permission)
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            request.decide(true)
            viewModel.tabs.clearPermission()
        } else {
            // Ask through the activity's UiHost path so the callback is wired
            // into the same launcher; decision persists in PermissionRouter.
            activity.requestAndroidPermissions(missing.toTypedArray(),
                object : org.mozilla.geckoview.GeckoSession.PermissionCallback {
                    override fun grant() {
                        request.decide(true)
                        viewModel.tabs.clearPermission()
                    }

                    override fun reject() {
                        request.decide(false)
                        viewModel.tabs.clearPermission()
                    }

                    override fun grant(p0: String?, p1: String?) {
                        grant()
                    }

                    override fun grant(
                        p0: org.mozilla.geckoview.GeckoSession.PermissionDelegate.MediaSource?,
                        p1: org.mozilla.geckoview.GeckoSession.PermissionDelegate.MediaSource?,
                    ) {
                        grant()
                    }
                })
        }
    }

    MaterialTheme {
        Surface(modifier = Modifier.fillMaxSize()) {
            Box(modifier = Modifier.fillMaxSize()) {
                when (screen) {
                    Screen.Browser -> BrowserScreen(activity, viewModel)
                    Screen.Tabs -> TabsScreen(viewModel)
                    Screen.History -> HistoryScreen(viewModel)
                    Screen.Bookmarks -> BookmarksScreen(viewModel)
                    Screen.Downloads -> DownloadsScreen(viewModel)
                    Screen.Settings -> SettingsScreen(viewModel)
                    Screen.Fingerprint -> FingerprintScreen(viewModel)
                    Screen.Vpn -> VpnScreen(activity, viewModel)
                    Screen.Dashboard -> DashboardScreen(viewModel)
                    Screen.About -> AboutScreen(viewModel)
                }

                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier.fillMaxSize(),
                )

                dialogs?.let { request ->
                    EngineDialog(request) { result -> activity.dismissDialog(result) }
                }
            }
        }
    }

    LaunchedEffect(snackbarMessage) {
        snackbarMessage?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeSnackbar()
        }
    }
}

private fun androidPermissionsFor(permission: Int): List<String> = when (permission) {
    org.mozilla.geckoview.GeckoSession.PermissionDelegate.PERMISSION_GEOLOCATION ->
        listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    else -> emptyList()
}
