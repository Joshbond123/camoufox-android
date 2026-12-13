package com.camoufox.browser.privacy

import android.content.Context
import android.content.Intent
import android.net.VpnService
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until

/**
 * Shared helpers for the on-device tunnel tests.
 *
 * WARP modes need the system VpnService consent (one dialog, persisted per
 * install). In CI the dialog has not been answered yet, so the helper
 * launches the consent activity and taps the affirmative button through
 * UiAutomator, then verifies that `VpnService.prepare()` returns null — a
 * real, observed grant, not an assumption.
 *
 * (`android.app.UiSelector` is not part of the public SDK, hence the
 * androidx.test.uiautomator library.)
 */
object TunnelTestSupport {

    private val AFFIRMATIVE = "(?i)^(ok|allow|accept|continue|yes)$"

    /** Returns true when VPN consent is granted (waiting up to ~45s). */
    fun ensureVpnConsent(context: Context): Boolean {
        val pending = VpnService.prepare(context) ?: return true
        pending.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(pending) }

        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val deadline = System.currentTimeMillis() + 45_000
        var clicked = false
        while (System.currentTimeMillis() < deadline) {
            if (VpnService.prepare(context) == null) return true
            if (!clicked) {
                val button = runCatching {
                    device.wait(Until.hasObject(By.textMatches(AFFIRMATIVE)), 3_000)
                    device.findObject(By.textMatches(AFFIRMATIVE))
                }.getOrNull()
                if (button != null) {
                    clicked = runCatching { button.click() }.getOrDefault(false)
                }
            }
            Thread.sleep(500)
        }
        return VpnService.prepare(context) == null
    }
}
