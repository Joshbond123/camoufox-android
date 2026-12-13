package com.camoufox.browser.privacy

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import com.camoufox.browser.CamoufoxApp
import com.camoufox.browser.vpn.warp.WarpIdentityStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * REAL Cloudflare WARP test on the CI emulator — no mocks:
 *
 *  1. anonymous enrolment (real POST to api.cloudflareclient.com, no
 *     account, no device identifiers — asserted in WarpClientTest);
 *  2. the system TUN comes up through the official GoBackend;
 *  3. a live https://www.cloudflare.com/cdn-cgi/trace through the tunnel
 *     must answer warp=on with a non-empty egress IP.
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
class WarpTunnelTest {

    private val app: CamoufoxApp
        get() = ApplicationProvider.getApplicationContext()

    @After
    fun tearDown() {
        runCatching { setModeBlocking(PrivacyMode.OFF) }
    }

    @Test(timeout = 240_000)
    fun warpTunnelUpAndTraceReportsWarpOn() {
        setModeBlocking(PrivacyMode.OFF)

        // WARP needs the system VPN consent (one dialog, persisted).
        // Fail loudly (never skip) if consent cannot be granted: a silent
        // skip would leave the WARP requirement unverified.
        org.junit.Assert.assertTrue(
            "VPN consent could not be granted on this emulator",
            TunnelTestSupport.ensureVpnConsent(app),
        )

        val error = setModeBlocking(PrivacyMode.WARP)
        assertNull("setMode(WARP) failed: $error", error)

        val state = app.privacy.state.value
        assertTrue("expected Active, got $state", state is PrivacyTunnelController.PrivacyState.Active)
        state as PrivacyTunnelController.PrivacyState.Active
        assertEquals(PrivacyMode.WARP, state.mode)
        assertTrue("warp tunnel not up", state.warpUp)

        // An anonymous device identity must exist (no account involved).
        assertNotNull("WARP identity missing", WarpIdentityStore(app).identity)

        // Live verification through the tunnel.
        val trace = Egress.cloudflareTrace()
        assertEquals("warp not active on egress: $trace", "on", trace.warp)
        assertNotNull("no egress IP", trace.ip)
        assertTrue("empty egress IP", !trace.ip.isNullOrBlank())
    }

    private fun setModeBlocking(mode: PrivacyMode): String? =
        kotlinx.coroutines.runBlocking { app.privacy.setMode(mode) }
}
