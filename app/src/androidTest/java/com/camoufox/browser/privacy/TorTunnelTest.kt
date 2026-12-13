package com.camoufox.browser.privacy

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import com.camoufox.browser.CamoufoxApp
import com.camoufox.browser.vpn.tor.TorrcBuilder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * REAL embedded-Tor test on the CI emulator — no mocks:
 *
 *  1. the bridge-only torrc is written (obfs4 via bundled lyrebird);
 *  2. TorService bootstraps over obfs4 bridges (≤300s);
 *  3. a raw SOCKS5 request through the local port reaches
 *     check.torproject.org and reports IsTor=true — the exit is a real Tor
 *     exit, observed over the network.
 *
 * The ISP-visible side is asserted structurally in TorrcBuilderTest
 * (UseBridges 1 + obfs4 only): Tor never speaks the directory protocol.
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
class TorTunnelTest {

    private val app: CamoufoxApp
        get() = ApplicationProvider.getApplicationContext()

    @After
    fun tearDown() {
        runCatching { setModeBlocking(PrivacyMode.OFF) }
    }

    @Test(timeout = 400_000)
    fun torBootstrapsAndExitIsTor() {
        // Start from a clean slate (other tunnel tests may have run first).
        setModeBlocking(PrivacyMode.OFF)
        assertEquals(PrivacyMode.OFF, PrivacyMode.persisted(app))

        // 1. + 2. start Tor and wait for bootstrap (real obfs4 handshakes).
        val error = setModeBlocking(PrivacyMode.TOR)
        assertNull("setMode(TOR) failed: $error", error)

        val state = app.privacy.state.value
        assertTrue("expected Active, got $state", state is PrivacyTunnelController.PrivacyState.Active)
        state as PrivacyTunnelController.PrivacyState.Active
        assertEquals(PrivacyMode.TOR, state.mode)
        assertTrue("tor not bootstrapped", state.torBootstrapped)
        val socksPort = state.socksPort
        assertNotNull("SOCKS port unknown", socksPort)
        assertTrue("bad socks port $socksPort", socksPort!! in 1024..65535)

        // The persisted engine prefs must point at the real port.
        assertEquals(PrivacyMode.TOR, PrivacyMode.persisted(app))
        assertEquals(socksPort, PrivacyMode.persistedSocksPort(app))

        // The generated torrc must exist, be bridge-only and reference the
        // bundled lyrebird — read it back from disk (TorService.getTorrc).
        val torrcFile = org.torproject.jni.TorService.getTorrc(app)
        assertTrue("torrc missing", torrcFile.exists())
        val torrc = torrcFile.readText()
        assertTrue(torrc.contains("UseBridges 1"))
        assertTrue(torrc.contains("ClientTransportPlugin obfs4 exec"))
        assertTrue(torrc.contains(File(app.applicationInfo.nativeLibraryDir, "liblyrebird.so").absolutePath))
        assertTrue("no bridges in torrc", TorrcBuilder.bridgeCount(torrc) >= 10)
        assertTrue("lyrebird binary missing", File(app.applicationInfo.nativeLibraryDir, "liblyrebird.so").exists())

        // 3. Live Tor exit verification through the SOCKS port (remote DNS).
        val check = Egress.torCheck(socksPort)
        assertTrue("exit is not Tor: $check", check.isTor)
        assertNotNull("no egress IP from tor check", check.ip)
    }

    /** setMode blocks until the tunnels are ready; wrap it for JUnit. */
    private fun setModeBlocking(mode: PrivacyMode): String? =
        kotlinx.coroutines.runBlocking { app.privacy.setMode(mode) }
}
