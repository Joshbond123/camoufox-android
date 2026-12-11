package com.camoufox.browser.engine

import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession

/**
 * Routes Gecko's page prompts (dialogs, file choosers, HTTP auth, unload
 * confirmations) to the activity. Stock Camoufox relies on its Juggler
 * automation layer for these; in the Android app they are real user UI.
 */
class PromptRouter(private val tabManager: TabManager) : GeckoSession.PromptDelegate {

    @Volatile
    var uiHost: UiHost? = null

    override fun onAlertPrompt(
        session: GeckoSession,
        prompt: GeckoSession.PromptDelegate.AlertPrompt,
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
        val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
        val host = uiHost
        if (host == null) {
            result.complete(prompt.dismiss())
            return result
        }
        host.showAlertDialog(prompt.title ?: "Alert", prompt.message ?: "") {
            result.complete(prompt.dismiss())
        }
        return result
    }

    override fun onButtonPrompt(
        session: GeckoSession,
        prompt: GeckoSession.PromptDelegate.ButtonPrompt,
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
        val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
        val host = uiHost
        if (host == null) {
            result.complete(prompt.dismiss())
            return result
        }
        host.showButtonDialog(
            title = prompt.title ?: "Confirm",
            message = prompt.message ?: "",
            positive = "OK",
            negative = "Cancel",
        ) { ok ->
            // ButtonPrompt button types: 0 = button 0 (OK), 1 = button 1 (Cancel).
            result.complete(prompt.confirm(if (ok) 0 else 1))
        }
        return result
    }

    override fun onTextPrompt(
        session: GeckoSession,
        prompt: GeckoSession.PromptDelegate.TextPrompt,
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
        val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
        val host = uiHost
        if (host == null) {
            result.complete(prompt.dismiss())
            return result
        }
        host.showTextDialog(prompt.title ?: "Input", prompt.message ?: "", prompt.defaultValue ?: "") { text ->
            if (text == null) result.complete(prompt.dismiss())
            else result.complete(prompt.confirm(text))
        }
        return result
    }

    override fun onAuthPrompt(
        session: GeckoSession,
        prompt: GeckoSession.PromptDelegate.AuthPrompt,
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
        val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
        val host = uiHost
        if (host == null) {
            result.complete(prompt.dismiss())
            return result
        }
        host.showAuthDialog(prompt.title ?: "Sign in", prompt.message ?: "") { creds ->
            if (creds == null) result.complete(prompt.dismiss())
            else result.complete(prompt.confirm(creds.first, creds.second))
        }
        return result
    }

    override fun onBeforeUnloadPrompt(
        session: GeckoSession,
        prompt: GeckoSession.PromptDelegate.BeforeUnloadPrompt,
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
        val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
        val host = uiHost
        if (host == null) {
            result.complete(prompt.confirm(AllowOrDeny.DENY))
            return result
        }
        host.showConfirmDialog(
            prompt.title ?: "Leave site?",
            prompt.message ?: "Changes you made may not be saved.",
        ) { leave ->
            result.complete(prompt.confirm(if (leave) AllowOrDeny.ALLOW else AllowOrDeny.DENY))
        }
        return result
    }

    override fun onRepostConfirmPrompt(
        session: GeckoSession,
        prompt: GeckoSession.PromptDelegate.RepostConfirmPrompt,
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
        val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
        val host = uiHost
        if (host == null) {
            result.complete(prompt.confirm(AllowOrDeny.DENY))
            return result
        }
        host.showConfirmDialog(
            prompt.title ?: "Resend form data?",
            "The page asks to repeat information it previously submitted.",
        ) { resend ->
            result.complete(prompt.confirm(if (resend) AllowOrDeny.ALLOW else AllowOrDeny.DENY))
        }
        return result
    }

    override fun onFilePrompt(
        session: GeckoSession,
        prompt: GeckoSession.PromptDelegate.FilePrompt,
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
        val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
        val host = uiHost
        val tab = tabManager.tabForSession(session)
        if (host == null || tab == null) {
            result.complete(prompt.dismiss())
            return result
        }

        // Camera capture (`<input capture>`) goes to the device camera app.
        if (prompt.capture != GeckoSession.PromptDelegate.FilePrompt.Capture.NONE) {
            launchCameraCapture(prompt, result)
            return result
        }

        val multiple =
            prompt.type == GeckoSession.PromptDelegate.FilePrompt.Type.MULTIPLE ||
                prompt.type == GeckoSession.PromptDelegate.FilePrompt.Type.FOLDER
        val request = PendingFilePicker(
            tabId = tab.id,
            acceptTypes = prompt.mimeTypes ?: emptyArray(),
            multiple = multiple,
        ) { uris ->
            if (uris.isEmpty()) {
                result.complete(prompt.dismiss())
            } else if (uris.size == 1) {
                result.complete(prompt.confirm(host.asContext(), android.net.Uri.parse(uris[0])))
            } else {
                result.complete(
                    prompt.confirm(host.asContext(), uris.map { android.net.Uri.parse(it) }.toTypedArray())
                )
            }
        }
        tabManager.submitFilePicker(request)
        return result
    }

    private fun launchCameraCapture(
        prompt: GeckoSession.PromptDelegate.FilePrompt,
        result: GeckoResult<GeckoSession.PromptDelegate.PromptResponse>,
    ) {
        val host = uiHost
        if (host == null) {
            result.complete(prompt.dismiss())
            return
        }
        host.launchCamera { uri ->
            if (uri == null) result.complete(prompt.dismiss())
            else result.complete(prompt.confirm(host.asContext(), uri))
        }
    }

    private fun UiHost.asContext(): android.content.Context =
        (this as? android.content.ContextProvider)?.appContext()
            ?: error("UiHost must provide a Context")
}

/** Implemented by the activity so prompts can reach a real Context. */
interface ContextProvider {
    fun appContext(): android.content.Context
}
