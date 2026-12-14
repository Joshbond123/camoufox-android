package com.camoufox.browser.privacy

import android.content.Context
import android.util.Log
import com.camoufox.browser.CamoufoxApp
import com.camoufox.browser.vpn.VpnController
import com.camoufox.browser.vpn.VpnContextWrapper
import com.camoufox.browser.vpn.VpnState
import com.camoufox.browser.vpn.WgTunnel
import com.camoufox.browser.vpn.tor.TorManager
import com.camoufox.browser.vpn.warp.WarpClient
import com.camoufox.browser.vpn.warp.WarpIdentityStore
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Orchestrates the built-in privacy tunnels:
 *
 *  - [Tor]      — embedded Tor with obfs4 bridges ([TorManager]);
 *  - [WARP]     — Cloudflare's free, account-less WARP as a full-tunnel
 *                 VpnService ([WarpClient] + official wireguard-android
 *                 GoBackend);
 *  - combined   — Tor started *after* the WARP tunnel is up, so every Tor
 *                 connection is carried inside WARP (the ISP only ever sees
 *                 WARP traffic).
 *
 * Reporting rules (same discipline as VpnController): `Active` is only set
 * after Tor announced circuit-established / GoBackend returned from UP;
 * failures roll back to a clean stopped state with the error preserved.
 * Proton VPN and these modes are mutually exclusive.
 */
class PrivacyTunnelController(private val context: Context) {

    private val app: CamoufoxApp get() = context.applicationContext as CamoufoxApp

    sealed class PrivacyState {
        data object Off : PrivacyState()
        data class Starting(val mode: PrivacyMode, val phase: String) : PrivacyState()
        data class Active(
            val mode: PrivacyMode,
            val torBootstrapped: Boolean,
            val warpUp: Boolean,
            val socksPort: Int?,
        ) : PrivacyState()
        data class Error(val mode: PrivacyMode, val reason: String) : PrivacyState()
    }

    private val _state = MutableStateFlow<PrivacyState>(PrivacyState.Off)
    val state: StateFlow<PrivacyState> = _state

    val tor = TorManager(context)

    private val scope = CoroutineScope(Dispatchers.IO)
    private val applying = AtomicBoolean(false)
    private val identityStore = WarpIdentityStore(context)
    private val warpClient = WarpClient()

    private val backend: GoBackend by lazy { GoBackend(VpnContextWrapper(context)) }
    private val warpTunnel = WgTunnel(WARP_TUNNEL_NAME)

    @Volatile
    private var warpUp = false

    /** True while the running Tor's bridge connections ride inside WARP. */
    @Volatile
    private var torRidingWarp = false

    /** Invoked after a successful apply so the caller can refresh the engine. */
    var onApplied: ((PrivacyMode) -> Unit)? = null

    /** Invoked when Tor reports a SOCKS port different from the persisted one. */
    var onSocksPortCorrected: ((Int) -> Unit)? = null

    val activeMode: PrivacyMode?
        get() = when (val s = _state.value) {
            is PrivacyState.Active -> s.mode
            is PrivacyState.Starting -> s.mode
            else -> null
        }

    val isWarpActive: Boolean get() = warpUp

    // ------------------------------------------------------------------
    // Mode switching
    // ------------------------------------------------------------------

    /**
     * Apply [target]. Returns null on success or a user-facing error
     * string. Blocks until the tunnels are ready (or failed) — callers run
     * it on Dispatchers.IO.
     */
    suspend fun setMode(target: PrivacyMode): String? = withContext(Dispatchers.IO) {
        if (!applying.compareAndSet(false, true)) return@withContext "Another tunnel change is in progress"
        try {
            applyInternal(target, notify = true)
        } finally {
            applying.set(false)
        }
    }

    /** Restore the persisted mode at app start (engine not yet involved). */
    fun restoreAtStartup() {
        val target = PrivacyMode.persisted(context)
        if (target == PrivacyMode.OFF) return
        scope.launch {
            if (!applying.compareAndSet(false, true)) return@launch
            try {
                applyInternal(target, notify = false)
            } finally {
                applying.set(false)
            }
        }
    }

    private suspend fun applyInternal(target: PrivacyMode, notify: Boolean): String? {
        val protonState = app.vpn.state.value
        if (target != PrivacyMode.OFF &&
            (protonState is VpnState.Connected || protonState is VpnState.Connecting)
        ) {
            val err = "Disconnect Proton VPN first — only one tunnel at a time"
            _state.value = PrivacyState.Error(target, err)
            return err
        }

        val needsWarp = target == PrivacyMode.WARP || target == PrivacyMode.TOR_OVER_WARP
        val needsTor = target == PrivacyMode.TOR || target == PrivacyMode.TOR_OVER_WARP

        // Tear down what is no longer needed, in reverse dependency order:
        // Tor first (it may be riding inside WARP), then WARP.
        if (!needsTor) {
            if (tor.isRunning) {
                _state.value = PrivacyState.Starting(target, "Stopping Tor")
                tor.stop()
            }
            torRidingWarp = false
        }
        if (!needsWarp && warpUp) {
            _state.value = PrivacyState.Starting(target, "Stopping WARP")
            stopWarp()
        }

        if (target == PrivacyMode.OFF) {
            PrivacyMode.persist(context, PrivacyMode.OFF)
            _state.value = PrivacyState.Off
            if (notify) onApplied?.invoke(PrivacyMode.OFF)
            Log.i(TAG, "Privacy tunnels off")
            return null
        }

        // WARP first when combined: Tor must ride inside the tunnel.
        if (needsWarp) {
            _state.value = PrivacyState.Starting(target, "Enrolling anonymous WARP device")
            val warpErr = ensureWarp()
            if (warpErr != null) {
                rollback(target, warpErr)
                return warpErr
            }
        }

        if (needsTor) {
            // Tor must be (re)started whenever it is not usable, and also
            // whenever the layer beneath it changes (direct <-> inside WARP),
            // because its existing bridge connections would otherwise survive
            // the route change half-broken.
            val mustRestart = !tor.isRunning ||
                !tor.state.value.bootstrapped ||
                torRidingWarp != needsWarp
            if (mustRestart) {
                _state.value = PrivacyState.Starting(target, "Starting Tor (obfs4 bridges)")
                tor.stop()
                tor.start()
                val ok = tor.awaitBootstrap(TOR_BOOTSTRAP_TIMEOUT_MS)
                if (!ok) {
                    val reason = tor.state.value.error
                        ?: "Tor did not bootstrap within ${TOR_BOOTSTRAP_TIMEOUT_MS / 1000}s"
                    tor.stop()
                    if (needsWarp) stopWarp()
                    torRidingWarp = false
                    rollback(target, reason)
                    return reason
                }
            }
            torRidingWarp = needsWarp
        }

        val socks = tor.state.value.socksPort
        if (needsTor && socks != null) {
            val persisted = PrivacyMode.persistedSocksPort(context)
            if (persisted != socks) {
                PrivacyMode.persistSocksPort(context, socks)
                // During user-triggered changes the caller restarts the
                // engine anyway (with the fresh port); only the startup
                // path needs the corrective restart from here.
                if (!notify) onSocksPortCorrected?.invoke(socks)
            }
        }

        PrivacyMode.persist(context, target)
        _state.value = PrivacyState.Active(
            mode = target,
            torBootstrapped = tor.state.value.bootstrapped,
            warpUp = warpUp,
            socksPort = tor.state.value.socksPort,
        )
        Log.i(TAG, "Privacy mode active: $target (warp=$warpUp, tor=${tor.state.value.bootstrapped})")
        if (notify) onApplied?.invoke(target)
        return null
    }

    private fun rollback(target: PrivacyMode, reason: String) {
        tor.stop()
        torRidingWarp = false
        stopWarp()
        PrivacyMode.persist(context, PrivacyMode.OFF)
        _state.value = PrivacyState.Error(target, reason)
        Log.w(TAG, "Mode $target failed: $reason")
    }

    // ------------------------------------------------------------------
    // WARP tunnel
    // ------------------------------------------------------------------

    private suspend fun ensureWarp(): String? {
        if (warpUp) return null
        return try {
            var identity = identityStore.identity
            if (identity == null) {
                identity = warpClient.register()
                identityStore.identity = identity
            }
            var config = try {
                warpClient.config(identity)
            } catch (e: Exception) {
                // Stale registration (API pruned it): re-enrol once.
                Log.i(TAG, "WARP config fetch failed, re-registering: ${e.message}")
                val fresh = warpClient.register()
                identityStore.identity = fresh
                warpClient.config(fresh)
            }
            val wgConfig = WgTunnel.buildWarpConfig(
                serverPublicKey = config.peerPublicKey,
                endpoint = config.endpoint,
                clientPrivateKey = identityStore.identity!!.privateKeyB64,
                addressV4 = config.addressV4,
                addressV6 = config.addressV6,
                dnsServers = config.dnsV4,
            )
            warpTunnel.config = wgConfig
            backend.setState(warpTunnel, Tunnel.State.UP, wgConfig)
            // Proton's wireguard-go state manager keeps the device INACTIVE
            // until SetNetworkAvailable(true) — without this the tunnel
            // accepts config but never transmits (tx_bytes stays0, no
            // handshake/keepalive, all traffic black-holes).
            backend.setNetworkAvailable(true)
            warpUp = true
            Log.i(TAG, "WARP tunnel UP (${config.endpoint})")
            startWarpDiagnostics()
            null
        } catch (e: Exception) {
            Log.w(TAG, "WARP start failed", e)
            warpUp = false
            "WARP failed: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    private fun stopWarp() {
        if (!warpUp) return
        runCatching { backend.setState(warpTunnel, Tunnel.State.DOWN, null) }
            .onFailure { Log.w(TAG, "WARP down failed", it) }
        warpUp = false
    }

    /**
     * One-shot datapath diagnosis a few seconds after the tunnel comes up:
     * dumps the WireGuard UAPI state (handshake age, rx/tx), the WG socket
     * fds, a DNS lookup and a direct TCP probe, plus the active network.
     * Distinguishes "handshake never completes" from "app traffic never
     * reaches the tunnel" when a trace or Tor bootstrap stalls.
     */
    private fun startWarpDiagnostics() {
        fun dumpUapi(tag: String) {
            runCatching {
                val hf = GoBackend::class.java.getDeclaredField("currentTunnelHandle")
                hf.isAccessible = true
                val handle = hf.getInt(backend)
                val cfg = com.proton.gopenpgp.wgAndroid.WgAndroid.wgGetConfig(handle)
                Log.i(TAG, "WARP-DIAG $tag uapi=${cfg.replace('\n', ' ')}")
            }.onFailure { Log.i(TAG, "WARP-DIAG $tag uapi-fail: $it") }
        }
        scope.launch {
            kotlinx.coroutines.delay(4_000)
            runCatching {
                val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
                val an = cm.activeNetwork
                val caps = cm.getNetworkCapabilities(an)
                val lp = cm.getLinkProperties(an)
                Log.i(
                    TAG,
                    "WARP-DIAG net active=$an vpn=${caps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)}" +
                        " iface=${lp?.interfaceName} dns=${lp?.dnsServers} routes=${lp?.routes}",
                )
            }.onFailure { Log.i(TAG, "WARP-DIAG net-fail: $it") }
            dumpUapi("t4")
            kotlinx.coroutines.withTimeoutOrNull(6_000) {
                runCatching {
                    val ips = java.net.InetAddress.getAllByName("www.cloudflare.com")
                    Log.i(TAG, "WARP-DIAG dns=${ips.joinToString()}")
                }.onFailure { Log.i(TAG, "WARP-DIAG dns-fail: $it") }
            } ?: Log.i(TAG, "WARP-DIAG dns TIMEOUT")
            kotlinx.coroutines.withTimeoutOrNull(6_000) {
                runCatching {
                    java.net.Socket().use { s ->
                        s.connect(java.net.InetSocketAddress("1.1.1.1", 443), 5_000)
                    }
                    Log.i(TAG, "WARP-DIAG tcp 1.1.1.1:443 OK")
                }.onFailure { Log.i(TAG, "WARP-DIAG tcp 1.1.1.1:443 FAIL: $it") }
            } ?: Log.i(TAG, "WARP-DIAG tcp TIMEOUT")
            // Second UAPI dump after the25s persistent-keepalive would have
            // fired: tx>0 with rx=0 proves UDP leaves but no reply comes back.
            kotlinx.coroutines.delay(23_000)
            dumpUapi("t27")
        }
    }

    // ------------------------------------------------------------------
    // Service / network callbacks (wired from ProtonVpnService + receiver)
    // ------------------------------------------------------------------

    fun onServiceDestroyed() {
        val s = _state.value
        if (!warpUp) return
        warpUp = false
        val mode = (s as? PrivacyState.Active)?.mode ?: return
        if (mode == PrivacyMode.WARP || mode == PrivacyMode.TOR_OVER_WARP) {
            if (app.vpn.killSwitch.value) {
                _state.value = PrivacyState.Starting(mode, "Reconnecting (kill switch)")
                scope.launch {
                    val err = ensureWarp()
                    if (err == null && mode == PrivacyMode.TOR_OVER_WARP && !tor.state.value.bootstrapped) {
                        tor.start()
                        tor.awaitBootstrap(TOR_BOOTSTRAP_TIMEOUT_MS)
                    }
                    _state.value = if (err == null) {
                        PrivacyState.Active(mode, tor.state.value.bootstrapped, warpUp, tor.state.value.socksPort)
                    } else {
                        PrivacyState.Error(mode, err)
                    }
                }
            } else {
                _state.value = PrivacyState.Error(mode, "WARP tunnel dropped (kill switch off)")
            }
        }
    }

    fun onNetworkAvailable(hasInternet: Boolean) {
        if (!warpUp) return
        runCatching { backend.setNetworkAvailable(hasInternet) }
            .onFailure { Log.w(TAG, "setNetworkAvailable failed", it) }
    }

    /** True when a privacy tunnel currently owns the device route. */
    fun blocksProtonConnect(): Boolean = warpUp || tor.isRunning

    companion object {
        private const val TAG = "PrivacyTunnel"
        const val WARP_TUNNEL_NAME = "camoufox-warp"
        const val TOR_BOOTSTRAP_TIMEOUT_MS = 300_000L
    }
}
