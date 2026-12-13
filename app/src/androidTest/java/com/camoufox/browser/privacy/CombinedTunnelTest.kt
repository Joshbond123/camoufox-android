package com.camoufox.browser.privacy

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import com.camoufox.browser.CamoufoxApp
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * REAL Tor-over-WARP test — the combined stack:
 *
 *  1. WARP TUN comes up first (anonymous enrolment + GoBackend);
 *  2. Tor then bootstraps — its obfs4 bridge connections are carried
 *     *inside* the WARP tunnel (the ISP-visible layer is WARP only);
 *  3. dual live evidence in one state:
 *       - direct socket  → cdn-cgi/trace says warp=on   (WARP carries all);
 *       - SOCKS socket   → check.torproject.org says IsTor=true (Tor exit).
 *
 * From the browser's point of view the stack is exactly what was asked
 * for: built-in Tor as the proxy, the free no-log tunnel as the outer/last
 * hop to the Internet.
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
class CombinedTunnelTest {

    private val app: CamoufoxApp
        get() = ApplicationProvider.getApplicationContext()

    @After
    fun tearDown() {
        runCatching { setModeBlocking(PrivacyMode.OFF) }
    }

    @Test(timeout = 500_000)
    fun torOverWarp_bothLayersVerifiedLive() {
        setModeBlocking(PrivacyMode.OFF)
        // Fail loudly (never skip) if consent cannot be granted: a silent
        // skip would leave the WARP requirement unverified.
        org.junit.Assert.assertTrue(
            "VPN consent could not be granted on this emulator",
            TunnelTestSupport.ensureVpnConsent(app),
        )

        val error = setModeBlocking(PrivacyMode.TOR_OVER_WARP)
        assertNull("setMode(TOR_OVER_WARP) failed: $error", error)

        val state = app.privacy.state.value
        assertTrue("expected Active, got $state", state is PrivacyTunnelController.PrivacyState.Active)
        state as PrivacyTunnelController.PrivacyState.Active
        assertEquals(PrivacyMode.TOR_OVER_WARP, state.mode)
        assertTrue("warp layer not up", state.warpUp)
        assertTrue("tor layer not bootstrapped", state.torBootstrapped)
        val socksPort = state.socksPort
        assertNotNull("SOCKS port unknown", socksPort)

        // Layer 1: every plain socket rides WARP…
        val trace = Egress.cloudflareTrace()
        assertEquals("warp not on direct egress: $trace", "on", trace.warp)
        assertNotNull(trace.ip)

        // …while the browser path (SOCKS) exits from a real Tor exit.
        val check = Egress.torCheck(socksPort!!)
        assertTrue("tor exit not observed: $check", check.isTor)

        // The mode persisted for the engine restart path.
        assertEquals(PrivacyMode.TOR_OVER_WARP, PrivacyMode.persisted(app))
    }

    private fun setModeBlocking(mode: PrivacyMode): String? =
        kotlinx.coroutines.runBlocking { app.privacy.setMode(mode) }
}
