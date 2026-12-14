package com.camoufox.browser.vpn

import android.content.Context
import android.util.Log
import com.camoufox.browser.CamoufoxApp
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Proton VPN orchestration: SRP login, certificate management, server
 * selection and the WireGuard tunnel (official `me.proton.vpn:wireguard-android`
 * GoBackend through our [ProtonVpnService]).
 *
 * Reported states come only from real backend events:
 *  - `Connected` is set after `GoBackend.setState(UP)` returns successfully;
 *  - `exitIp` is set only after `vpn/v1/location` answers *through* the tunnel;
 *  - a service death always moves the state out of `Connected`.
 */
class VpnController(private val context: Context) {

    private val app: CamoufoxApp get() = context.applicationContext as CamoufoxApp
    private val credentials = CredentialStore(context)
    val api = ProtonApi(credentials)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow<VpnState>(VpnState.Disconnected)
    val state: StateFlow<VpnState> = _state

    private val _killSwitch = MutableStateFlow(
        prefsGet(KILL_SWITCH, true)
    )
    val killSwitch: StateFlow<Boolean> = _killSwitch

    private val backend: GoBackend by lazy { GoBackend(VpnContextWrapper(context)) }
    private val tunnel = WgTunnel(WgTunnel.TUNNEL_NAME)

    private val connecting = AtomicBoolean(false)
    private var lastServerId: String? = null
    private var service: ProtonVpnService? = null

    val isLoggedIn: Boolean get() = credentials.isLoggedIn

    fun setKillSwitch(enabled: Boolean) {
        _killSwitch.value = enabled
        prefsSet(KILL_SWITCH, enabled)
    }

    // ------------------------------------------------------------------
    // Auth
    // ------------------------------------------------------------------

    /**
     * SRP login. [secondFactorCode] is sent only when the account requires
     * 2FA (the UI prompts for it after [VpnState] login reports it via
     * [NeedSecondFactor]). Returns true when the session is fully usable.
     */
    suspend fun login(
        username: String,
        password: ByteArray,
        secondFactorCode: String? = null,
    ): LoginOutcome = withContext(Dispatchers.IO) {
        try {
            val result = api.login(username, password)
            if (result.requiresSecondFactor) {
                val code = secondFactorCode ?: return@withContext LoginOutcome.NeedSecondFactor
                api.completeSecondFactor(code)
            }
            ensureKeysAndCertificate()
            LoginOutcome.Success
        } catch (e: Exception) {
            Log.w(TAG, "VPN login failed: ${e.javaClass.simpleName}")
            LoginOutcome.Error(e.message ?: "Login failed")
        }
    }

    suspend fun logout() = withContext(Dispatchers.IO) {
        runCatching { disconnect() }
        api.logout()
        credentials.clearAll()
    }

    // ------------------------------------------------------------------
    // Connection
    // ------------------------------------------------------------------

    /**
     * Connect to [serverId] (null = quick connect). Runs the full pipeline:
     * login check -> certificate -> server list -> GoBackend UP -> location
     * verification through the tunnel.
     */
    suspend fun connect(serverId: String? = null) = withContext(Dispatchers.IO) {
        if (!connecting.compareAndSet(false, true)) return@withContext
        try {
            // Only one device-wide tunnel at a time: the built-in Tor/WARP
            // modes own the route while active.
            if (app.privacy.blocksProtonConnect()) {
                _state.value = VpnState.Failed(
                    "Built-in Tor/WARP is active — disable it before connecting to Proton"
                )
                return@withContext
            }
            if (!credentials.isLoggedIn) {
                _state.value = VpnState.Failed("Not logged in to Proton VPN")
                return@withContext
            }
            _state.value = VpnState.Connecting("Preparing keys")
            ensureKeysAndCertificate()

            _state.value = VpnState.Connecting("Selecting server")
            val logicals = api.getLogicals()
            val server = pickServer(logicals, serverId)
                ?: run {
                    _state.value = VpnState.Failed("No online Proton servers available")
                    return@withContext
                }
            val domain = server.domains.firstOrNull { it.publicKeyX25519 != null }
                ?: run {
                    _state.value = VpnState.Failed("Server ${server.name} has no WireGuard endpoint")
                    return@withContext
                }
            val port = domain.ports.firstOrNull() ?: FALLBACK_PORT
            val entryIp = domain.entryIp
                ?: run {
                    _state.value = VpnState.Failed("Server ${server.name} has no entry IP")
                    return@withContext
                }

            _state.value = VpnState.Connecting("Establishing tunnel to ${server.name}")
            val config = WgTunnel.buildConfig(
                serverPublicKeyX25519 = domain.publicKeyX25519!!,
                entryIp = entryIp,
                port = port,
                clientPrivateKeyX25519 = requireNotNull(credentials.x25519Key) { "missing WG key" },
                ipv6Enabled = true,
            )
            tunnel.config = config
            backend.setState(tunnel, Tunnel.State.UP, config)
            // Proton's wireguard-go state manager keeps the device INACTIVE
            // until SetNetworkAvailable(true) — required after every UP.
            backend.setNetworkAvailable(true)
            lastServerId = server.id
            _state.value = VpnState.Connected(
                serverName = server.name,
                country = server.exitCountry,
                city = server.city,
                exitIp = null,
                location = null,
            )

            // Publish the exit location to the fingerprint layer.
            val apiLocation = runCatching { api.getLocation() }.getOrNull()
            val location = VpnLocation(
                countryCode = apiLocation?.country?.takeIf { it.isNotEmpty() } ?: server.exitCountry,
                city = server.city,
                timezone = timezoneForCountry(
                    apiLocation?.country?.takeIf { it.isNotEmpty() } ?: server.exitCountry
                ),
                latitude = apiLocation?.latitude ?: server.latitude,
                longitude = apiLocation?.longitude ?: server.longitude,
            )
            app.engine.vpnLocation = location
            _state.value = (VpnState.Connected(
                serverName = server.name,
                country = location.countryCode ?: server.exitCountry,
                city = server.city,
                exitIp = apiLocation?.ip?.takeIf { it.isNotEmpty() },
                location = location,
            ))
            Log.i(TAG, "VPN connected via ${server.name} (${location.countryCode})")
        } catch (e: Exception) {
            Log.w(TAG, "VPN connect failed", e)
            _state.value = VpnState.Failed(e.message ?: e.javaClass.simpleName)
            runCatching { backend.setState(tunnel, Tunnel.State.DOWN, null) }
        } finally {
            connecting.set(false)
        }
    }

    suspend fun disconnect() = withContext(Dispatchers.IO) {
        val current = _state.value
        if (current is VpnState.Disconnected) return@withContext
        _state.value = VpnState.Disconnecting
        try {
            backend.setState(tunnel, Tunnel.State.DOWN, null)
        } catch (e: Exception) {
            Log.w(TAG, "VPN disconnect error", e)
        }
        app.engine.vpnLocation = null
        _state.value = VpnState.Disconnected
    }

    /**
     * Called by the service when it dies while we believed the tunnel was
     * up. With the kill switch enabled we immediately retry; the WireGuard
     * interface itself is blocking (GoBackend setBlocking), so traffic is
     * dropped rather than leaked during the gap.
     */
    fun onServiceDestroyed() {
        service = null
        val wasConnected = _state.value is VpnState.Connected
        if (!wasConnected) return
        app.engine.vpnLocation = null
        if (_killSwitch.value && lastServerId != null) {
            _state.value = VpnState.Connecting("Reconnecting (kill switch)")
            scope.launch {
                delay(500)
                connect(lastServerId)
            }
        } else {
            _state.value = VpnState.Disconnected
        }
    }

    fun onServiceCreated(svc: ProtonVpnService) {
        service = svc
    }

    /** Forwarded by [NetworkChangeReceiver] to keep WG sockets alive across roams. */
    fun onNetworkAvailable(hasInternet: Boolean) {
        runCatching { backend.setNetworkAvailable(hasInternet) }
            .onFailure { Log.w(TAG, "setNetworkAvailable failed", it) }
    }

    /** Connect to the first online free-tier server (quick connect). */
    suspend fun quickConnect() = connect(null)

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private suspend fun ensureKeysAndCertificate() {
        val now = System.currentTimeMillis()
        val certValid = !credentials.certificatePem.isNullOrEmpty() &&
            credentials.certificateExpiresAt > now + CERT_RENEW_MARGIN_MS
        if (certValid && !credentials.x25519Key.isNullOrEmpty()) return

        val keys = ProtonKeys.generate()
        credentials.privateKeyPem = keys.privateKeyPkixPem
        credentials.x25519Key = keys.toX25519Base64()
        val (cert, expiresAt) = api.fetchCertificate(keys.publicKeyPkixPem)
        credentials.certificatePem = cert
        credentials.certificateExpiresAt = expiresAt
    }

    private fun pickServer(
        logicals: List<ProtonApi.LogicalServer>,
        serverId: String?,
    ): ProtonApi.LogicalServer? {
        val online = logicals.filter { it.domains.isNotEmpty() }
        if (serverId != null) return online.find { it.id == serverId }
        // Quick connect: free tier first, skip Secure Core/Tor gateways.
        val plain = online.filter {
            (it.features and (FEATURE_SECURE_CORE or FEATURE_TOR)) == 0
        }
        val free = plain.filter { it.tier == 0 }
        val pool = free.ifEmpty { plain }
        return pool.shuffled().firstOrNull()
    }

    private fun prefsGet(key: String, default: Boolean): Boolean =
        context.getSharedPreferences("camoufox_vpn", Context.MODE_PRIVATE)
            .getBoolean(key, default)

    private fun prefsSet(key: String, value: Boolean) {
        context.getSharedPreferences("camoufox_vpn", Context.MODE_PRIVATE)
            .edit().putBoolean(key, value).apply()
    }

    sealed class LoginOutcome {
        data object Success : LoginOutcome()
        data object NeedSecondFactor : LoginOutcome()
        data class Error(val message: String) : LoginOutcome()
    }

    companion object {
        private const val TAG = "VpnController"
        private const val KILL_SWITCH = "kill_switch"
        private const val FALLBACK_PORT = 443
        private const val CERT_RENEW_MARGIN_MS = 60 * 60 * 1000L
        const val FEATURE_SECURE_CORE = 1
        const val FEATURE_TOR = 2

        /** Country code -> IANA timezone (subset covering Proton's fleet). */
        fun timezoneForCountry(country: String): String? = when (country.uppercase()) {
            "US" -> "America/New_York"
            "CA" -> "America/Toronto"
            "MX" -> "America/Mexico_City"
            "BR" -> "America/Sao_Paulo"
            "AR" -> "America/Argentina/Buenos_Aires"
            "GB" -> "Europe/London"
            "IE" -> "Europe/Dublin"
            "FR" -> "Europe/Paris"
            "DE" -> "Europe/Berlin"
            "NL" -> "Europe/Amsterdam"
            "BE" -> "Europe/Brussels"
            "ES" -> "Europe/Madrid"
            "IT" -> "Europe/Rome"
            "CH" -> "Europe/Zurich"
            "AT" -> "Europe/Vienna"
            "SE" -> "Europe/Stockholm"
            "NO" -> "Europe/Oslo"
            "DK" -> "Europe/Copenhagen"
            "FI" -> "Europe/Helsinki"
            "IS" -> "Atlantic/Reykjavik"
            "PL" -> "Europe/Warsaw"
            "CZ" -> "Europe/Prague"
            "PT" -> "Europe/Lisbon"
            "RO" -> "Europe/Bucharest"
            "HU" -> "Europe/Budapest"
            "UA" -> "Europe/Kyiv"
            "GR" -> "Europe/Athens"
            "TR" -> "Europe/Istanbul"
            "RU" -> "Europe/Moscow"
            "IN" -> "Asia/Kolkata"
            "SG" -> "Asia/Singapore"
            "JP" -> "Asia/Tokyo"
            "KR" -> "Asia/Seoul"
            "HK" -> "Asia/Hong_Kong"
            "TW" -> "Asia/Taipei"
            "AU" -> "Australia/Sydney"
            "NZ" -> "Pacific/Auckland"
            "AE" -> "Asia/Dubai"
            "SA" -> "Asia/Riyadh"
            "IL" -> "Asia/Jerusalem"
            "EG" -> "Africa/Cairo"
            "ZA" -> "Africa/Johannesburg"
            "NG" -> "Africa/Lagos"
            "KE" -> "Africa/Nairobi"
            else -> null
        }
    }
}
