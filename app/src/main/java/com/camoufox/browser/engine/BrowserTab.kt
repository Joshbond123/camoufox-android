package com.camoufox.browser.engine

import android.net.Uri
import com.camoufox.browser.fingerprint.FingerprintSettings
import com.camoufox.browser.fingerprint.IdentityPresets
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.WebResponse
import java.util.UUID

/** Immutable snapshot of one tab, consumed by the UI. */
data class TabState(
    val id: String,
    val url: String = "",
    val title: String = "",
    val isLoading: Boolean = false,
    val progress: Int = 0,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val isPrivate: Boolean = false,
    val desktopMode: Boolean = false,
    val isSecure: Boolean = false,
    val finderCurrent: Int = 0,
    val finderTotal: Int = 0,
    val finderActive: Boolean = false,
)

/**
 * One browser tab: a [GeckoSession] plus the delegates that turn Gecko
 * events into [TabState]. Delegates mirror the desktop Camoufox behaviour
 * where applicable (e.g. popup blocker parity falls out of stock Firefox
 * defaults; new windows arrive via [TabListener.onNewSession]).
 */
class BrowserTab(
    val id: String = UUID.randomUUID().toString(),
    val isPrivate: Boolean,
    private val listener: TabListener,
    fingerprint: FingerprintSettings,
) {
    val session = GeckoSession()

    private val _state = MutableStateFlow(TabState(id = id, isPrivate = isPrivate))
    val state: StateFlow<TabState> = _state

    var desktopMode: Boolean = false
        private set

    private val identity = when (fingerprint.identityMode) {
        FingerprintSettings.IdentityMode.DEVICE -> null
        FingerprintSettings.IdentityMode.DESKTOP ->
            IdentityPresets.forPreset(fingerprint.desktopPreset)
    }

    fun open(runtime: GeckoRuntime) {
        applySessionSettings()
        session.open(runtime)
        session.setContentDelegate(contentDelegate)
        session.setProgressDelegate(progressDelegate)
        session.setNavigationDelegate(navigationDelegate)
        session.setHistoryDelegate(historyDelegate)
        session.setPermissionDelegate(listener.permissionDelegate)
        session.setPromptDelegate(listener.promptDelegate)
    }

    /** Desktop site mode: viewport + UA + CSS media queries flip together. */
    fun setDesktopMode(enabled: Boolean) {
        if (desktopMode == enabled) return
        desktopMode = enabled
        applySessionSettings()
        _state.update { it.copy(desktopMode = enabled) }
        // Reload so the server sees the new UA on the next request.
        val url = _state.value.url
        if (url.isNotEmpty()) session.loadUri(url)
    }

    private fun applySessionSettings() {
        val builder = session.settings.let { GeckoSessionSettings.Builder(it) }
        if (identity != null || desktopMode) {
            builder.userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_DESKTOP)
            builder.viewportMode(GeckoSessionSettings.VIEWPORT_MODE_DESKTOP)
        } else {
            builder.userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
            builder.viewportMode(GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
        }
        builder.usePrivateMode(isPrivate)
        builder.useTrackingProtection(true)
        val settings = builder.build()
        // Apply onto the live settings object.
        session.settings.userAgentMode = settings.userAgentMode
        session.settings.viewportMode = settings.viewportMode
        session.settings.useTrackingProtection = settings.useTrackingProtection
    }

    fun loadUri(uri: String) {
        session.loadUri(normalizeInput(uri))
    }

    fun back() = session.goBack()
    fun forward() = session.goForward()
    fun reload() = session.reload()
    fun stop() = session.stop()

    private var finderQuery: String = ""

    fun find(query: String) {
        finderQuery = query
        if (query.isEmpty()) {
            session.finder.clear()
            _state.update { it.copy(finderActive = false, finderCurrent = 0, finderTotal = 0) }
            return
        }
        session.finder.find(query, GeckoSession.FINDER_FIND_FORWARD)
            .accept({ result ->
                _state.update {
                    it.copy(
                        finderActive = true,
                        finderCurrent = result.current,
                        finderTotal = result.total,
                    )
                }
            }, { /* find errors are non-fatal */ })
    }

    fun findNext(backwards: Boolean = false) {
        val current = _state.value
        if (!current.finderActive || finderQuery.isEmpty()) return
        val flags = if (backwards) GeckoSession.FINDER_FIND_BACKWARDS else GeckoSession.FINDER_FIND_FORWARD
        session.finder.find(finderQuery, flags).accept({ result ->
            _state.update { it.copy(finderCurrent = result.current, finderTotal = result.total) }
        }, { })
    }

    fun close() {
        runCatching { session.close() }
    }

    // ------------------------------------------------------------------
    // Delegates
    // ------------------------------------------------------------------

    private val contentDelegate = object : GeckoSession.ContentDelegate {
        override fun onTitleChange(session: GeckoSession, title: String?) {
            _state.update { it.copy(title = title ?: it.title) }
        }

        override fun onCloseRequest(session: GeckoSession) {
            listener.onCloseRequest(this@BrowserTab)
        }

        override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
            listener.onDownloadResponse(this@BrowserTab, response)
        }

        override fun onCrash(session: GeckoSession) = reload()
        override fun onKill(session: GeckoSession) = reload()

        // Unused overrides.
        override fun onPreviewImage(session: GeckoSession, url: String?) {}
        override fun onFocusRequest(session: GeckoSession) {}
        override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) {}
        override fun onMetaViewportFitChange(session: GeckoSession, value: String?) {}
        override fun onContextMenu(session: GeckoSession, x: Int, y: Int, element: GeckoSession.ContentDelegate.ContextElement?) {}
        override fun onPointerIconChange(session: GeckoSession, icon: android.view.PointerIcon?) {}
        override fun onWebAppManifest(session: GeckoSession, manifest: org.json.JSONObject?) {}
        override fun onSlowScript(session: GeckoSession, url: String): GeckoResult<org.mozilla.geckoview.SlowScriptResponse> =
            GeckoResult.fromValue(org.mozilla.geckoview.SlowScriptResponse.CONTINUE)
        override fun onShowDynamicToolbar(session: GeckoSession) {}
        override fun onHideDynamicToolbar(session: GeckoSession) {}
        override fun onFirstComposite(session: GeckoSession) {}
        override fun onFirstContentfulPaint(session: GeckoSession) {}
        override fun onPaintStatusReset(session: GeckoSession) {}
    }

    private val progressDelegate = object : GeckoSession.ProgressDelegate {
        override fun onPageStart(session: GeckoSession, url: String?) {
            _state.update { it.copy(isLoading = true, progress = 0, url = url ?: it.url) }
        }

        override fun onPageStop(session: GeckoSession, success: Boolean) {
            _state.update { it.copy(isLoading = false, progress = 100) }
        }

        override fun onProgressChange(session: GeckoSession, progress: Int) {
            _state.update { it.copy(progress = progress.coerceIn(0, 100)) }
        }

        override fun onSecurityChange(session: GeckoSession, info: GeckoSession.ProgressDelegate.SecurityInformation?) {
            _state.update { it.copy(isSecure = info?.isSecure == true) }
        }

        override fun onSessionStateChange(session: GeckoSession, state: GeckoSession.SessionState?) {
            listener.onSessionStateChange(this@BrowserTab, state)
        }
    }

    private val navigationDelegate = object : GeckoSession.NavigationDelegate {
        override fun onLocationChange(
            session: GeckoSession,
            url: String?,
            permissions: MutableList<GeckoSession.PermissionDelegate.ContentPermission>?,
            isSameDocument: Boolean?,
        ) {
            url ?: return
            _state.update { it.copy(url = url) }
            listener.onLocationChange(this@BrowserTab, url)
        }

        override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
            _state.update { it.copy(canGoBack = canGoBack) }
        }

        override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
            _state.update { it.copy(canGoForward = canGoForward) }
        }

        override fun onLoadRequest(
            session: GeckoSession,
            request: GeckoSession.NavigationDelegate.LoadRequest,
        ): GeckoResult<AllowOrDeny> {
            // Camoufox keeps Firefox's popup blocker and navigation rules;
            // stock Gecko already enforces them. Only upgrade-safety policy
            // lives here: block insecure subframe loads to secure pages is
            // handled by Gecko's HTTPS-Only defaults.
            return GeckoResult.fromValue(AllowOrDeny.ALLOW)
        }

        override fun onSubframeLoadRequest(
            session: GeckoSession,
            request: GeckoSession.NavigationDelegate.LoadRequest,
        ): GeckoResult<AllowOrDeny> = GeckoResult.fromValue(AllowOrDeny.ALLOW)

        override fun onNewSession(session: GeckoSession, url: String?): GeckoResult<GeckoSession> {
            url ?: return GeckoResult.fromException(IllegalArgumentException("null url"))
            return listener.onNewSession(this@BrowserTab, url)
        }

        override fun onLoadError(
            session: GeckoSession,
            url: String?,
            error: org.mozilla.geckoview.WebRequestError?,
        ): GeckoResult<String> {
            // about:neterror pages are generated by Gecko; nothing to rewrite.
            return GeckoResult.fromValue(url)
        }
    }

    private val historyDelegate = object : GeckoSession.HistoryDelegate {
        override fun onVisited(
            session: GeckoSession,
            url: String?,
            title: String?,
            flags: Int,
        ): GeckoResult<Boolean> {
            if (url != null && !isPrivate && url.startsWith("http")) {
                listener.onHistoryVisited(this@BrowserTab, url, title)
            }
            return GeckoResult.fromValue(true)
        }

        override fun getVisited(session: GeckoSession, urls: Array<out String>): GeckoResult<BooleanArray> {
            return GeckoResult.fromValue(BooleanArray(urls.size))
        }

        override fun hasVisitedHostSince(
            session: GeckoSession,
            host: String?,
            start: Long,
            end: Long,
        ): GeckoResult<Boolean> = GeckoResult.fromValue(false)

        override fun onHistoryStateChange(session: GeckoSession, history: GeckoSession.HistoryDelegate.HistoryList?) {}
    }

    /** Tracks the find query so next/previous keep the same term. */
    fun noteFinderQuery(query: String) {
        finderQuery = query
    }

    companion object {
        /** Address bar input -> navigable URI (search falls back to DuckDuckGo). */
        fun normalizeInput(raw: String): String {
            val input = raw.trim()
            if (input.isEmpty()) return "about:blank"
            if (input.startsWith("about:") || input.startsWith("file:") ||
                input.startsWith("data:") || input.startsWith("resource:")
            ) return input
            val schemeMatch = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://").containsMatchIn(input)
            if (schemeMatch) return input
            val looksLikeHost = Regex(
                "^(?:[a-zA-Z0-9-]+\\.)+[a-zA-Z]{2,}(?::\\d+)?(?:/[^\\s]*)?$"
            ).containsMatchIn(input) && !input.contains(' ')
            return if (looksLikeHost) "https://$input"
            else "https://duckduckgo.com/?q=" + Uri.encode(input)
        }
    }
}

/** Cross-tab events routed to the [TabManager]. */
interface TabListener {
    fun onNewSession(from: BrowserTab, url: String): GeckoResult<GeckoSession>
    fun onCloseRequest(tab: BrowserTab)
    fun onLocationChange(tab: BrowserTab, url: String)
    fun onHistoryVisited(tab: BrowserTab, url: String, title: String?)
    fun onDownloadResponse(tab: BrowserTab, response: WebResponse)
    fun onSessionStateChange(tab: BrowserTab, state: GeckoSession.SessionState?)

    /** Delegates shared by every tab. */
    val permissionDelegate: GeckoSession.PermissionDelegate
    val promptDelegate: GeckoSession.PromptDelegate
}
