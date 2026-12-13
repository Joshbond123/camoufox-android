package com.camoufox.browser.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.camoufox.browser.MainActivity
import com.camoufox.browser.BrowserViewModel
import com.camoufox.browser.Screen
import com.camoufox.browser.privacy.Egress
import com.camoufox.browser.privacy.PrivacyMode
import com.camoufox.browser.privacy.PrivacyTunnelController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Built-in privacy tunnels: Tor (built in), Cloudflare's free WARP, and the
 * combined Tor-over-WARP stack, plus live egress verification.
 *
 * Every status line here is backed by an observation: Tor progress comes
 * from the daemon's bootstrap status, WARP egress from a real
 * cdn-cgi/trace request through the tunnel, Tor egress from a real
 * check.torproject.org request through the local SOCKS port.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrivacyScreen(activity: MainActivity, viewModel: BrowserViewModel) {
    val context = LocalContext.current
    val state by viewModel.privacyState.collectAsState()
    val scope = rememberCoroutineScope()

    var traceResult by remember { mutableStateOf<String?>(null) }
    var torResult by remember { mutableStateOf<String?>(null) }
    var verifying by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Privacy tunnels") },
                navigationIcon = {
                    IconButton(onClick = { viewModel.navigate(com.camoufox.browser.Screen.Settings) }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                    navigationIconContentColor = MaterialTheme.colorScheme.onSurface,
                ),
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { Spacer(Modifier.height(4.dp)) }

            // ---- Live state ------------------------------------------------
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Current state", style = MaterialTheme.typography.titleMedium)
                        when (val s = state) {
                            is PrivacyTunnelController.PrivacyState.Off ->
                                Text("Off — direct connection")
                            is PrivacyTunnelController.PrivacyState.Starting ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    CircularProgressIndicator(Modifier.width(16.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.width(10.dp))
                                    Text("${s.mode.label}: ${s.phase}…")
                                }
                            is PrivacyTunnelController.PrivacyState.Active -> {
                                Text("${s.mode.label} — active", color = MaterialTheme.colorScheme.primary)
                                if (s.mode == PrivacyMode.TOR || s.mode == PrivacyMode.TOR_OVER_WARP) {
                                    Text(
                                        "Tor bootstrapped: ${s.torBootstrapped} · SOCKS 127.0.0.1:${s.socksPort ?: "?"} · obfs4 bridges",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                }
                                if (s.mode == PrivacyMode.WARP || s.mode == PrivacyMode.TOR_OVER_WARP) {
                                    Text(
                                        "WARP tunnel: up",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                }
                                if (s.mode == PrivacyMode.TOR_OVER_WARP) {
                                    Text(
                                        "Layering: browser → Tor → WARP → Internet (ISP sees only WARP)",
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                            is PrivacyTunnelController.PrivacyState.Error ->
                                Text(
                                    "Error (${s.mode.label}): ${s.reason}",
                                    color = MaterialTheme.colorScheme.error,
                                )
                        }
                    }
                }
            }

            // ---- Mode selection --------------------------------------------
            item {
                Text("Traffic mode", style = MaterialTheme.typography.titleMedium)
            }
            items(PrivacyMode.entries) { mode ->
                ModeCard(
                    mode = mode,
                    selected = when (val s = state) {
                        is PrivacyTunnelController.PrivacyState.Active -> s.mode == mode
                        is PrivacyTunnelController.PrivacyState.Starting -> s.mode == mode
                        else -> mode == PrivacyMode.OFF && state is PrivacyTunnelController.PrivacyState.Off
                    },
                    busy = state is PrivacyTunnelController.PrivacyState.Starting,
                    onClick = { activity.requestPrivacyMode(mode) },
                )
            }

            // ---- Live verification ------------------------------------------
            item {
                Text("Live egress verification", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Measured through the active tunnel — not assumed.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        verifying = true
                                        traceResult = withContext(Dispatchers.IO) {
                                            runCatching {
                                                val t = Egress.cloudflareTrace()
                                                "ip=${t.ip} warp=${t.warp} loc=${t.loc}"
                                            }.getOrElse { "trace failed: ${it.message}" }
                                        }
                                        verifying = false
                                    }
                                },
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = null, Modifier.width(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Cloudflare trace")
                            }
                            OutlinedButton(
                                onClick = {
                                    val port = (state as? PrivacyTunnelController.PrivacyState.Active)?.socksPort
                                        ?: PrivacyMode.persistedSocksPort(context)
                                    scope.launch {
                                        verifying = true
                                        torResult = withContext(Dispatchers.IO) {
                                            runCatching {
                                                val c = Egress.torCheck(port)
                                                "IsTor=${c.isTor} ip=${c.ip} (via :$port)"
                                            }.getOrElse { "tor check failed: ${it.message}" }
                                        }
                                        verifying = false
                                    }
                                },
                                enabled = !verifying,
                            ) {
                                Icon(Icons.Default.Check, contentDescription = null, Modifier.width(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("check.torproject.org")
                            }
                        }
                        if (verifying) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.width(16.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(10.dp))
                                Text("Verifying…", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        traceResult?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                        }
                        torResult?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
            }

            // ---- Facts -------------------------------------------------------
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Info, contentDescription = null, Modifier.width(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("What these modes do", style = MaterialTheme.typography.titleMedium)
                        }
                        Text(
                            "• Tor (built in): the embedded Tor daemon (libtor + lyrebird) runs inside " +
                                "this app — no separate install. It uses only obfs4 bridges, so your ISP " +
                                "sees obfs4 traffic, not the Tor directory protocol.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            "• WARP: Cloudflare's free tier, no account or e-mail — an anonymous device " +
                                "keypair is generated on this phone. Data practices per Cloudflare's " +
                                "1.1.1.1 Application privacy policy: no link is retained between your " +
                                "source IP and the sites you visit; the anonymised connection report " +
                                "can be disabled in the WARP app (we never send it).",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            "• Tor over WARP: Tor connects through the WARP tunnel, so the ISP sees only " +
                            "WARP. From the browser's view Tor is the proxy and WARP is the last hop — " +
                            "the combined stack you asked for.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            "• All non-Off modes force WebRTC off and route DNS through the tunnel — " +
                            "no device details (IP, DNS, WebRTC candidates) leave outside the tunnel. " +
                            "Only one tunnel (Proton or these) can be active at a time.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }

            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun ModeCard(
    mode: PrivacyMode,
    selected: Boolean,
    busy: Boolean,
    onClick: () -> Unit,
) {
    Card(
        onClick = onClick,
        enabled = !busy,
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
        ),
    ) {
        Row(
            Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(mode.label, style = MaterialTheme.typography.titleSmall)
                Text(mode.description, style = MaterialTheme.typography.bodySmall)
            }
            if (selected) {
                Icon(Icons.Default.Check, contentDescription = "selected")
            }
        }
    }
}
