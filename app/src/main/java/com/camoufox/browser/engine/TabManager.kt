package com.camoufox.browser.engine

import android.util.Log
import com.camoufox.browser.CamoufoxApp
import com.camoufox.browser.fingerprint.FingerprintSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebResponse
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Owns every [BrowserTab]: creation, selection, closing and session
 * restoration. One [GeckoSession] per tab, private tabs get their own
 * context (Camoufox's per-context isolation, mapped onto GeckoView's
 * private mode + tracking protection).
 */
class TabManager(
    private val app: CamoufoxApp,
    private val fingerprint: FingerprintSettings,
) : TabListener {

    private val tabs = ConcurrentHashMap<String, BrowserTab>()
    private val order = mutableListOf<String>()

    /** Website permission decisions (persisted per origin). */
    val permissionRouter = PermissionRouter(app.database, this).also {
        it.attach(app.applicationContext)
    }

    /** Page dialogs and file choosers. */
    val promptRouter = PromptRouter(this)

    /** Attached by the activity so prompts can reach real UI. */
    var uiHost: UiHost?
        get() = promptRouter.uiHost
        set(value) {
            promptRouter.uiHost = value
            permissionRouter.uiHost = value
        }

    private val _tabStates = MutableStateFlow<List<TabState>>(emptyList())
    val tabStates: StateFlow<List<TabState>> = _tabStates

    private val _selectedId = MutableStateFlow<String?>(null)
    val selectedId: StateFlow<String?> = _selectedId

    /** Emitted when a site asks for camera/mic/geolocation/notifications. */
    private val _permissionRequests = MutableStateFlow<PendingPermission?>(null)
    val permissionRequests: StateFlow<PendingPermission?> = _permissionRequests

    /** Emitted when a file chooser needs the UI (SAF picker). */
    private val _filePickerRequests = MutableStateFlow<PendingFilePicker?>(null)
    val filePickerRequests: StateFlow<PendingFilePicker?> = _filePickerRequests

    val selectedTab: BrowserTab?
        get() = _selectedId.value?.let { tabs[it] }

    fun currentStates(): List<TabState> = _tabStates.value

    fun createTab(url: String? = null, private: Boolean = false, select: Boolean = true): BrowserTab {
        val runtime = app.engine.requireRuntime()
        val tab = BrowserTab(isPrivate = private, listener = this, fingerprint = fingerprint)
        tabs[tab.id] = tab
        synchronized(order) { order.add(tab.id) }
        tab.open(runtime)
        publish()
        if (select) select(tab.id)
        tab.loadUri(url ?: HOME_URL)
        return tab
    }

    fun select(id: String) {
        val tab = tabs[id] ?: return
        _selectedId.value = id
        tab.session.setActive(true)
        // Only the selected session stays active; GeckoView pauses others.
        tabs.values.forEach { other ->
            if (other.id != id) other.session.setActive(false)
        }
        publish()
    }

    fun close(id: String) {
        val tab = tabs.remove(id) ?: return
        synchronized(order) { order.remove(id) }
        tab.close()
        if (_selectedId.value == id) {
            val next = synchronized(order) { order.lastOrNull() }
            if (next != null) select(next) else {
                _selectedId.value = null
                // Last tab closed: open a fresh one so the browser stays usable.
                createTab()
            }
        }
        publish()
    }

    fun closeAll(includePrivate: Boolean = true) {
        val ids = synchronized(order) { order.toList() }
        ids.forEach { id ->
            val tab = tabs[id] ?: return@forEach
            if (tab.isPrivate && !includePrivate) return@forEach
            close(id)
        }
        if (tabs.isEmpty()) createTab()
    }

    fun restoreSession(entries: List<Pair<String, Boolean>>) {
        if (entries.isEmpty()) return
        entries.forEach { (url, private) -> createTab(url = url, private = private, select = false) }
        synchronized(order) { order.firstOrNull() }?.let { select(it) }
    }

    fun snapshotUrls(): List<Pair<String, Boolean>> {
        val selected = _selectedId.value
        return synchronized(order) { order.toList() }
            .mapNotNull { id -> tabs[id]?.let { tab ->
                val url = tab.state.value.url.takeIf { it.isNotEmpty() && it != "about:blank" }
                if (url != null) url to tab.isPrivate else null
            } }
            .let { list ->
                // Keep the selected tab first so restore reopens it last-selected.
                if (selected == null) list
                else list.sortedBy { (url, _) ->
                    if (tabs[selected]?.state?.value?.url == url) 0 else 1
                }
            }
    }

    fun shutdown() {
        tabs.values.forEach { it.close() }
        tabs.clear()
        synchronized(order) { order.clear() }
    }

    private fun publish() {
        val states = synchronized(order) {
            order.mapNotNull { tabs[it]?.state?.value }
        }
        _tabStates.value = states
    }

    init {
        // Keep the published list in sync as tab states change.
        // (Each tab's flow is collected by the UI; this refresh handles ordering.)
    }

    // ------------------------------------------------------------------
    // TabListener
    // ------------------------------------------------------------------

    override fun onNewSession(from: BrowserTab, url: String): GeckoResult<GeckoSession> {
        return try {
            val tab = createTab(url = url, private = from.isPrivate, select = true)
            GeckoResult.fromValue(tab.session)
        } catch (e: Exception) {
            Log.w(TAG, "onNewSession failed", e)
            GeckoResult.fromException(e)
        }
    }

    override fun onCloseRequest(tab: BrowserTab) = close(tab.id)

    override fun onLocationChange(tab: BrowserTab, url: String) {
        publish()
        // Refresh the tab list snapshot so the switcher shows updated URLs.
        _tabStates.update { states ->
            states.map { if (it.id == tab.id) tab.state.value else it }
        }
    }

    override fun onHistoryVisited(tab: BrowserTab, url: String, title: String?) {
        app.database.addHistory(url, title)
    }

    override fun onDownloadResponse(tab: BrowserTab, response: WebResponse) {
        app.downloadHandler.enqueue(tab.id, response)
    }

    override fun onSessionStateChange(tab: BrowserTab, state: GeckoSession.SessionState?) {
        // Persisted by SessionStore on pause; nothing to do per-event.
    }

    override val permissionDelegate: GeckoSession.PermissionDelegate
        get() = permissionRouter

    override val promptDelegate: GeckoSession.PromptDelegate
        get() = promptRouter

    /** Routes a permission request from a tab into the UI flow. */
    fun submitPermission(request: PendingPermission) {
        _permissionRequests.value = request
    }

    fun clearPermission() {
        _permissionRequests.value = null
    }

    fun submitFilePicker(request: PendingFilePicker) {
        _filePickerRequests.value = request
    }

    fun clearFilePicker() {
        _filePickerRequests.value = null
    }

    /** Finds the tab owning a session (used by prompt/permission plumbing). */
    fun tabForSession(session: GeckoSession): BrowserTab? =
        tabs.values.firstOrNull { it.session === session }

    /** GeckoSession of a tab id (for the GeckoView host). */
    fun sessionFor(id: String): GeckoSession? = tabs[id]?.session

    /** BrowserTab by id. */
    fun tabFor(id: String): BrowserTab? = tabs[id]

    companion object {
        private const val TAG = "TabManager"
        const val HOME_URL = "https://duckduckgo.com"
    }
}

/** A website permission prompt awaiting a user decision. */
data class PendingPermission(
    val tabId: String,
    val origin: String,
    val permission: Int,
    val permissionName: String,
    val isPrivate: Boolean,
    /** Continuation: call exactly once with the user's decision. */
    val decide: (Boolean) -> Unit,
)

/** A file chooser request awaiting the SAF picker. */
data class PendingFilePicker(
    val tabId: String,
    val acceptTypes: Array<String>,
    val multiple: Boolean,
    /** Continuation: call with the chosen content URIs (empty to cancel). */
    val decide: (List<String>) -> Unit,
) {
    override fun equals(other: Any?): Boolean = this === other
    override fun hashCode(): Int = System.identityHashCode(this)
}
