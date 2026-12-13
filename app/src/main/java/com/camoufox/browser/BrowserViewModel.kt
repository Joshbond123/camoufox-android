package com.camoufox.browser

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.camoufox.browser.data.BrowserDatabase
import com.camoufox.browser.engine.BrowserEngine
import com.camoufox.browser.engine.TabManager
import com.camoufox.browser.fingerprint.FingerprintSettings
import com.camoufox.browser.privacy.PrivacyMode
import com.camoufox.browser.privacy.PrivacyTunnelController
import com.camoufox.browser.vpn.VpnController
import com.camoufox.browser.vpn.VpnState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** UI navigation destinations (simple backstack, no external nav library). */
sealed class Screen {
    data object Browser : Screen()
    data object Tabs : Screen()
    data object History : Screen()
    data object Bookmarks : Screen()
    data object Downloads : Screen()
    data object Settings : Screen()
    data object Fingerprint : Screen()
    data object Vpn : Screen()
    data object Privacy : Screen()
    data object Dashboard : Screen()
    data object About : Screen()
}

class BrowserViewModel(private val app: CamoufoxApp) : ViewModel() {

    val tabStates: StateFlow<List<com.camoufox.browser.engine.TabState>> = app.tabManager.tabStates
    val selectedTabId: StateFlow<String?> = app.tabManager.selectedId
    val vpnState: StateFlow<VpnState> = app.vpn.state
    val killSwitch: StateFlow<Boolean> = app.vpn.killSwitch
    val permissionRequests = app.tabManager.permissionRequests

    val engine: BrowserEngine get() = app.engine
    val tabs: TabManager get() = app.tabManager
    val database: BrowserDatabase get() = app.database
    val fingerprint: FingerprintSettings get() = app.fingerprintSettings
    val vpn: VpnController get() = app.vpn

    private val _screen = MutableStateFlow<Screen>(Screen.Browser)
    val screen: StateFlow<Screen> = _screen

    private val _findState = MutableStateFlow<FindUiState?>(null)
    val findState: StateFlow<FindUiState?> = _findState

    private val _addressBar = MutableStateFlow(AddressBarState())
    val addressBar: StateFlow<AddressBarState> = _addressBar

    private val _snackbar = MutableStateFlow<String?>(null)
    val snackbar: StateFlow<String?> = _snackbar

    private val _bookmarked = MutableStateFlow(false)
    val bookmarked: StateFlow<Boolean> = _bookmarked

    var pendingServerId: String? = null
        internal set

    private var sessionRestored = false

    data class FindUiState(
        val query: String = "",
        val current: Int = 0,
        val total: Int = 0,
        val visible: Boolean = false,
    )

    data class AddressBarState(
        val text: String = "",
        val focused: Boolean = false,
        val loading: Boolean = false,
        val progress: Int = 0,
        val secure: Boolean = false,
        val canGoBack: Boolean = false,
        val canGoForward: Boolean = false,
        val title: String = "",
        val url: String = "",
        val desktopMode: Boolean = false,
        val isPrivate: Boolean = false,
    )

    init {
        // Mirror the selected tab's state into the address bar model.
        viewModelScope.launch {
            tabStates.collect { states ->
                val selected = selectedTabId.value?.let { id -> states.find { it.id == id } }
                if (selected != null) {
                    _addressBar.value = AddressBarState(
                        text = if (_addressBar.value.focused) _addressBar.value.text else selected.url,
                        focused = _addressBar.value.focused,
                        loading = selected.isLoading,
                        progress = selected.progress,
                        secure = selected.isSecure,
                        canGoBack = selected.canGoBack,
                        canGoForward = selected.canGoForward,
                        title = selected.title,
                        url = selected.url,
                        desktopMode = selected.desktopMode,
                        isPrivate = selected.isPrivate,
                    )
                    _bookmarked.value = runCatching {
                        database.isBookmarked(selected.url)
                    }.getOrDefault(false)
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Session
    // ------------------------------------------------------------------

    fun restoreSessionIfNeeded() {
        if (sessionRestored) return
        sessionRestored = true
        viewModelScope.launch {
            val saved = app.sessionStore.load()
            if (saved.isEmpty()) {
                tabs.createTab()
            } else {
                tabs.restoreSession(saved)
            }
        }
    }

    fun persistSession() {
        runCatching { app.sessionStore.save(tabs.snapshotUrls(), null) }
    }

    // ------------------------------------------------------------------
    // Navigation
    // ------------------------------------------------------------------

    fun tabCount(): Int = tabStates.value.size

    fun navigate(screen: Screen) {
        _screen.value = screen
    }

    fun goBackFromScreen(): Boolean {
        val current = _screen.value
        return if (current != Screen.Browser) {
            _screen.value = Screen.Browser
            true
        } else {
            false
        }
    }

    /** Returns true if the back press was consumed. */
    fun handleBack(): Boolean {
        if (_findState.value?.visible == true) {
            closeFind()
            return true
        }
        if (_addressBar.value.focused) {
            _addressBar.value = _addressBar.value.copy(focused = false, text = _addressBar.value.url)
            return true
        }
        return goBackFromScreen()
    }

    fun showSnackbar(message: String?) {
        _snackbar.value = message
    }

    fun consumeSnackbar() {
        _snackbar.value = null
    }

    // ------------------------------------------------------------------
    // Tabs / browsing
    // ------------------------------------------------------------------

    fun selectTab(id: String) {
        tabs.select(id)
        _screen.value = Screen.Browser
    }

    fun closeTab(id: String) {
        tabs.close(id)
    }

    fun newTab(private: Boolean = false) {
        tabs.createTab(private = private)
        _screen.value = Screen.Browser
    }

    fun openInNewTab(url: String, private: Boolean) {
        restoreSessionIfNeeded()
        tabs.createTab(url = url, private = private)
        _screen.value = Screen.Browser
    }

    fun navigateTo(input: String) {
        val tab = tabs.selectedTab ?: return
        tab.loadUri(input)
        _addressBar.value = _addressBar.value.copy(focused = false, text = input)
    }

    fun onAddressFocus(focused: Boolean) {
        _addressBar.value = _addressBar.value.copy(
            focused = focused,
            text = if (focused) _addressBar.value.url else _addressBar.value.text,
        )
    }

    fun onAddressChange(text: String) {
        _addressBar.value = _addressBar.value.copy(text = text)
    }

    fun goBack() = tabs.selectedTab?.back()
    fun goForward() = tabs.selectedTab?.forward()
    fun reload() = tabs.selectedTab?.reload()
    fun stop() = tabs.selectedTab?.stop()

    fun toggleDesktopMode() {
        val tab = tabs.selectedTab ?: return
        tab.setDesktopMode(!tab.desktopMode)
        showSnackbar(if (!tab.desktopMode) "Desktop site mode on" else "Desktop site mode off")
    }

    fun toggleBookmark() {
        val url = _addressBar.value.url
        if (url.isEmpty()) return
        viewModelScope.launch {
            if (database.isBookmarked(url)) {
                database.removeBookmark(url)
                _bookmarked.value = false
                showSnackbar("Bookmark removed")
            } else {
                database.addBookmark(url, _addressBar.value.title.ifEmpty { null })
                _bookmarked.value = true
                showSnackbar("Bookmarked")
            }
        }
    }

    // ------------------------------------------------------------------
    // Find in page
    // ------------------------------------------------------------------

    fun openFind() {
        _findState.value = FindUiState(visible = true)
    }

    fun closeFind() {
        tabs.selectedTab?.find("")
        _findState.value = null
    }

    fun onFindQuery(query: String) {
        val tab = tabs.selectedTab ?: return
        tab.find(query)
        _findState.value = FindUiState(
            query = query,
            current = tab.state.value.finderCurrent,
            total = tab.state.value.finderTotal,
            visible = true,
        )
        viewModelScope.launch {
            tab.state.collect { s ->
                if (_findState.value?.visible == true && s.finderActive) {
                    _findState.value = _findState.value?.copy(current = s.finderCurrent, total = s.finderTotal)
                }
            }
        }
    }

    fun findNext(backwards: Boolean) = tabs.selectedTab?.findNext(backwards)

    // ------------------------------------------------------------------
    // VPN
    // ------------------------------------------------------------------

    fun runPendingConnect() {
        val serverId = pendingServerId
        pendingServerId = null
        viewModelScope.launch {
            vpn.connect(serverId)
            val state = vpnState.value
            if (state is VpnState.Failed) showSnackbar("VPN: ${state.reason}")
        }
    }

    fun vpnConsentDenied() {
        pendingServerId = null
        showSnackbar("VPN permission denied")
    }

    fun requestConnect(serverId: String? = null) {
        pendingServerId = serverId
        runPendingConnect()
    }

    fun disconnectVpn() {
        viewModelScope.launch { vpn.disconnect() }
    }

    fun setKillSwitch(enabled: Boolean) = vpn.setKillSwitch(enabled)

    // ------------------------------------------------------------------
    // Built-in privacy tunnels (Tor / WARP)
    // ------------------------------------------------------------------

    /** Live state of the privacy tunnels for the privacy screen/dashboard. */
    val privacyState: kotlinx.coroutines.flow.StateFlow<PrivacyTunnelController.PrivacyState>
        get() = app.privacy.state

    var pendingPrivacyMode: PrivacyMode? = null

    /** Apply the mode chosen on the privacy screen (consent already handled). */
    fun runPendingPrivacyMode() {
        val mode = pendingPrivacyMode ?: return
        pendingPrivacyMode = null
        viewModelScope.launch {
            val err = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                app.privacy.setMode(mode)
            }
            if (err != null) {
                showSnackbar(err)
                return@launch
            }
            // Restart the engine so the proxy/WebRTC startup prefs match the
            // mode (the file was rewritten by setMode via the persisted store).
            runCatching { engine.restart() }
                .onSuccess { showSnackbar("Privacy mode: ${mode.label}") }
                .onFailure { showSnackbar("Applied, but engine restart failed") }
        }
    }

    fun privacyConsentDenied() {
        pendingPrivacyMode = null
        showSnackbar("VPN permission denied")
    }

    // ------------------------------------------------------------------
    // Settings / engine
    // ------------------------------------------------------------------

    /** Apply fingerprint changes: restart the engine so they are real. */
    fun restartEngine() {
        viewModelScope.launch {
            showSnackbar("Restarting engine…")
            runCatching { engine.restart() }
                .onFailure { showSnackbar("Engine restart failed") }
                .onSuccess { showSnackbar("Engine restarted with new identity") }
        }
    }
}
