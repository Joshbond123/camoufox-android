package com.camoufox.browser

import android.Manifest
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.camoufox.browser.engine.ContextProvider
import com.camoufox.browser.engine.PendingFilePicker
import com.camoufox.browser.engine.UiHost
import com.camoufox.browser.ui.CamoufoxAppUi
import com.camoufox.browser.vpn.NetworkChangeReceiver
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.mozilla.geckoview.GeckoSession
import java.io.File

/** A native dialog routed from the engine layer to Compose. */
data class UiDialogRequest(
    val kind: Kind,
    val title: String,
    val message: String,
    val defaultValue: String = "",
    val onResult: (Any?) -> Unit,
) {
    enum class Kind { ALERT, TEXT, BUTTON, AUTH, CONFIRM }
}

class MainActivity : ComponentActivity(), UiHost, ContextProvider {

    private val app: CamoufoxApp get() = application as CamoufoxApp

    private val _dialogs = MutableStateFlow<UiDialogRequest?>(null)
    val dialogs: StateFlow<UiDialogRequest?> = _dialogs

    private val _filePicker = MutableStateFlow<PendingFilePicker?>(null)
    val filePicker: StateFlow<PendingFilePicker?> = _filePicker

    private var pendingAndroidPermissions: ((Boolean) -> Unit)? = null
    private var pendingCameraResult: ((Uri?) -> Unit)? = null
    private var cameraOutputUri: Uri? = null

    private lateinit var networkReceiver: NetworkChangeReceiver

    private val vpnConsentLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                viewModel.runPendingConnect()
            } else {
                viewModel.vpnConsentDenied()
            }
        }

    private val privacyConsentLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                viewModel.runPendingPrivacyMode()
            } else {
                viewModel.privacyConsentDenied()
            }
        }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
            val allGranted = grants.values.all { it }
            pendingAndroidPermissions?.invoke(allGranted)
            pendingAndroidPermissions = null
        }

    private val filePickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            val pending = _filePicker.value
            _filePicker.value = null
            pending?.decide(uris.map { it.toString() })
        }

    private val singleFilePickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            val pending = _filePicker.value
            _filePicker.value = null
            pending?.decide(listOfNotNull(uri?.toString()))
        }

    private val cameraLauncher =
        registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
            val callback = pendingCameraResult
            pendingCameraResult = null
            callback?.invoke(if (ok) cameraOutputUri else null)
            cameraOutputUri = null
        }

    private val notificationLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* optional */ }

    lateinit var viewModel: BrowserViewModel
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        viewModel = ViewModelProvider(
            this,
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    BrowserViewModel(app) as T
            }
        )[BrowserViewModel::class.java]

        // Restore the previous session before the UI paints.
        if (savedInstanceState == null) {
            viewModel.restoreSessionIfNeeded()
        }

        // Handle "open with" / share intents.
        handleViewIntent(intent)

        // Network changes keep the WG tunnel alive across roams.
        networkReceiver = NetworkChangeReceiver()
        registerReceiver(
            networkReceiver,
            IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION),
        )

        maybeRequestNotificationPermission()

        setContent {
            CamoufoxAppUi(
                activity = this,
                viewModel = viewModel,
            )
        }
    }

    private var privacyRestored = false

    override fun onResume() {
        super.onResume()
        // Restore the persisted privacy tunnel now that the app is in the
        // foreground — starting TorService/VpnService from a background
        // process is not allowed, and Application.onCreate is too early.
        // Guarded so it runs once per activity instance.
        if (!privacyRestored) {
            privacyRestored = true
            app.privacy.restoreAtStartup()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleViewIntent(intent)
    }

    private fun handleViewIntent(intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_VIEW -> intent.dataString?.let { url ->
                viewModel.openInNewTab(url, private = false)
            }
            Intent.ACTION_SEND -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                if (!text.isNullOrBlank()) viewModel.openInNewTab(text, private = false)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        app.tabManager.uiHost = this
    }

    override fun onStop() {
        app.tabManager.uiHost = null
        viewModel.persistSession()
        super.onStop()
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(networkReceiver) }
        super.onDestroy()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (!viewModel.handleBack()) {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    private fun maybeRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // ------------------------------------------------------------------
    // UiHost
    // ------------------------------------------------------------------

    override fun appContext(): android.content.Context = applicationContext

    override fun requestAndroidPermissions(
        permissions: Array<String>,
        callback: GeckoSession.PermissionDelegate.Callback,
    ) {
        val missing = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            callback.grant()
            return
        }
        pendingAndroidPermissions = { allGranted ->
            if (allGranted) callback.grant() else callback.reject()
        }
        permissionLauncher.launch(missing.toTypedArray())
    }

    override fun launchFilePicker(request: PendingFilePicker) {
        _filePicker.value = request
        val mimes = request.acceptTypes.filter { it.isNotBlank() }
            .ifEmpty { listOf("*/*") }
        if (request.multiple) {
            filePickerLauncher.launch(mimes.toTypedArray())
        } else {
            singleFilePickerLauncher.launch(arrayOf(mimes.first()))
        }
    }

    override fun launchCamera(onResult: (Uri?) -> Unit) {
        try {
            val dir = File(filesDir, "captures").apply { mkdirs() }
            val file = File(dir, "capture_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            cameraOutputUri = uri
            pendingCameraResult = onResult
            cameraLauncher.launch(uri)
        } catch (e: Exception) {
            Log.w("MainActivity", "camera launch failed", e)
            pendingCameraResult = null
            onResult(null)
        }
    }

    override fun showAlertDialog(title: String, message: String, onResult: (Boolean) -> Unit) {
        _dialogs.value = UiDialogRequest(UiDialogRequest.Kind.ALERT, title, message) {
            onResult(it as Boolean)
        }
    }

    override fun showTextDialog(
        title: String,
        message: String,
        defaultValue: String,
        onResult: (String?) -> Unit,
    ) {
        _dialogs.value =
            UiDialogRequest(UiDialogRequest.Kind.TEXT, title, message, defaultValue) {
                onResult(it as String?)
            }
    }

    override fun showButtonDialog(
        title: String,
        message: String,
        positive: String,
        negative: String,
        onResult: (Boolean) -> Unit,
    ) {
        _dialogs.value = UiDialogRequest(UiDialogRequest.Kind.BUTTON, title, message) {
            onResult(it as Boolean)
        }
    }

    override fun showAuthDialog(
        title: String,
        message: String,
        onResult: (Pair<String, String>?) -> Unit,
    ) {
        _dialogs.value = UiDialogRequest(UiDialogRequest.Kind.AUTH, title, message) {
            @Suppress("UNCHECKED_CAST")
            onResult(it as Pair<String, String>?)
        }
    }

    override fun showConfirmDialog(title: String, message: String, onResult: (Boolean) -> Unit) {
        _dialogs.value = UiDialogRequest(UiDialogRequest.Kind.CONFIRM, title, message) {
            onResult(it as Boolean)
        }
    }

    fun dismissDialog(result: Any?) {
        val request = _dialogs.value ?: return
        _dialogs.value = null
        request.onResult(result)
    }

    fun dismissFilePicker() {
        val pending = _filePicker.value ?: return
        _filePicker.value = null
        pending.decide(emptyList())
    }

    /** Entry point used by the VPN screen: asks for VpnService consent first. */
    fun requestVpnConnect(serverId: String?) {
        viewModel.pendingServerId = serverId
        val prepare: Intent? = android.net.VpnService.prepare(this)
        if (prepare != null) {
            vpnConsentLauncher.launch(prepare)
        } else {
            viewModel.runPendingConnect()
        }
    }

    /**
     * Entry point used by the privacy screen. Modes that establish a
     * device-wide TUN (WARP, Tor over WARP) need the same VpnService
     * consent as Proton; pure Tor mode is app-local (SOCKS) and needs none.
     */
    fun requestPrivacyMode(mode: com.camoufox.browser.privacy.PrivacyMode) {
        viewModel.pendingPrivacyMode = mode
        val needsTunnel =
            mode == com.camoufox.browser.privacy.PrivacyMode.WARP ||
                mode == com.camoufox.browser.privacy.PrivacyMode.TOR_OVER_WARP
        val prepare: Intent? =
            if (needsTunnel) android.net.VpnService.prepare(this) else null
        if (prepare != null) {
            privacyConsentLauncher.launch(prepare)
        } else {
            viewModel.runPendingPrivacyMode()
        }
    }
}
