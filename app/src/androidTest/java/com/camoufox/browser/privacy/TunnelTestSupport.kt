package com.camoufox.browser.privacy

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry

/**
 * Shared helpers for the on-device tunnel tests.
 *
 * WARP modes need the system VpnService consent (one dialog, persisted per
 * install). In CI the dialog has not been answered yet, so the helper
 * launches the consent activity and clicks the affirmative button with
 * UiAutomation (no extra test dependencies), then verifies that
 * `VpnService.prepare()` now returns null — a real, observed grant, not an
 * assumption.
 */
object TunnelTestSupport {

    /** Returns true when VPN consent is granted (waiting up to ~45s). */
    fun ensureVpnConsent(context: Context): Boolean {
        val pending = VpnService.prepare(context) ?: return true
        pending.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(pending) }

        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        val deadline = System.currentTimeMillis() + 45_000
        var clicked = false
        while (System.currentTimeMillis() < deadline) {
            if (VpnService.prepare(context) == null) return true
            if (!clicked) {
                val button = findAffirmativeButton(ui)
                if (button != null) {
                    val ok = runCatching {
                        button.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    }.getOrDefault(false)
                    clicked = ok
                }
            }
            Thread.sleep(500)
        }
        return VpnService.prepare(context) == null
    }

    /**
     * Affirmative labels across API levels: OK / Allow / Accept /
     * Continue. Returns the node of the first matching enabled button.
     */
    private fun findAffirmativeButton(
        ui: android.app.UiAutomation,
    ): AccessibilityNodeInfo? {
        val selector = android.app.UiSelector()
            .clickable(true)
            .enabled(true)
            .textMatches("(?i)^(ok|allow|accept|continue|yes)$")
        val node = runCatching { ui.findObject(selector) }.getOrNull()
        return node?.takeIf { it.exists() }
    }
}
