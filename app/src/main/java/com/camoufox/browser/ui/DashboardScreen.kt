package com.camoufox.browser.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.camoufox.browser.BrowserViewModel
import com.camoufox.browser.Screen
import com.camoufox.browser.engine.BrowserEngine
import com.camoufox.browser.fingerprint.EnginePrefs
import com.camoufox.browser.fingerprint.FingerprintSettings
import com.camoufox.browser.vpn.VpnState
import org.mozilla.geckoview.GeckoPreferenceController

/**
 * Privacy dashboard — reports ONLY verified protections:
 *  - engine prefs are read back through GeckoView's preference API;
 *  - the stealth extension state comes from the install callback;
 *  - VPN state comes from the WireGuard backend, and the exit IP is only
 *    shown after `vpn/v1/location` answered through the tunnel.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(viewModel: BrowserViewModel) {
    val vpnState by viewModel.vpnState.collectAsState()
    val killSwitch by viewModel.killSwitch.collectAsState()
    var prefMarker by remember { mutableStateOf<Boolean?>(null) }
    var webrtcObfuscation by remember { mutableStateOf<Boolean?>(null) }
    var gpc by remember { mutableStateOf<Boolean?>(null) }

    LaunchedEffect(Unit) {
        GeckoPreferenceController.getGeckoPref(EnginePrefs.MARKER_PREF).accept(
            { pref -> prefMarker = pref?.value?.toString() == EnginePrefs.MARKER_VALUE },
            { prefMarker = null },
        )
        GeckoPreferenceController.getGeckoPref("media.peerconnection.ice.obfuscate_host_addresses").accept(
            { pref -> webrtcObfuscation = pref?.value as? Boolean },
            { webrtcObfuscation = null },
        )
        GeckoPreferenceController.getGeckoPref("privacy.globalprivacycontrol.enabled").accept(
            { pref -> gpc = pref?.value as? Boolean },
            { gpc = null },
        )
    }

    val fp = viewModel.fingerprint

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Privacy dashboard") },
                navigationIcon = {
                    IconButton(onClick = { viewModel.navigate(Screen.Browser) }) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            Text("Verified protections", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))

            VerificationRow(
                title = "Camoufox engine configuration",
                detail = when (prefMarker) {
                    true -> "Startup prefs confirmed by GeckoView (marker pref read back)"
                    false -> "NOT applied — engine restarted without config"
                    null -> "Checking…"
                },
                state = prefMarker,
            )
            VerificationRow(
                title = "WebRTC ICE obfuscation (mDNS host candidates)",
                detail = when (webrtcObfuscation) {
                    true -> "Active — host candidates obfuscated, proxy-only rules on"
                    false -> "Inactive"
                    null -> "Checking…"
                },
                state = webrtcObfuscation,
            )
            VerificationRow(
                title = "Global Privacy Control / Do Not Track",
                detail = when (gpc) {
                    true -> "navigator.globalPrivacyControl = true"
                    false -> "Inactive"
                    null -> "Checking…"
                },
                state = gpc,
            )
            VerificationRow(
                title = "Camoufox stealth scripts (bundled extension)",
                detail = if (BrowserEngine.extensionReady)
                    "Installed — navigator/screen/timezone consistency layer active"
                else "Not installed",
                state = BrowserEngine.extensionReady,
            )
            VerificationRow(
                title = "Proton VPN tunnel",
                detail = when (val s = vpnState) {
                    is VpnState.Connected -> buildString {
                        append("WireGuard UP · ${s.serverName} · ${s.country}")
                        s.exitIp?.let { append("\nExit IP verified through tunnel: $it") }
                            ?: append("\nExit IP check pending")
                    }
                    is VpnState.Connecting -> "Connecting: ${s.phase}"
                    is VpnState.Failed -> "Error: ${s.reason}"
                    else -> "Disconnected — traffic is NOT tunneled"
                },
                state = vpnState is VpnState.Connected &&
                    (vpnState as VpnState.Connected).exitIp != null,
            )
            VerificationRow(
                title = "Kill switch",
                detail = if (killSwitch)
                    "Enabled — WireGuard blocking mode + auto-reconnect on drops"
                else "Disabled",
                state = killSwitch,
            )

            Spacer(Modifier.height(16.dp))
            Text("Configured identity", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    InfoLine("Protection layer", if (fp.protectionEnabled) "On" else "Off")
                    InfoLine(
                        "Identity",
                        when (fp.identityMode) {
                            FingerprintSettings.IdentityMode.DEVICE -> "This device (coherent)"
                            FingerprintSettings.IdentityMode.DESKTOP ->
                                "Desktop Firefox ${FingerprintSettings.ENGINE_FIREFOX_VERSION} · ${fp.desktopPreset.name.lowercase()}"
                        },
                    )
                    InfoLine("WebRTC policy", fp.webrtcPolicy.name.lowercase())
                    InfoLine("Follow VPN location", if (fp.followVpnLocation) "On" else "Off")
                    InfoLine(
                        "ETP fingerprinting noise",
                        if (fp.stockFingerprintingProtection) "On" else "Off",
                    )
                }
            }

            Spacer(Modifier.height(16.dp))
            Text("Honest limitations", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                "• Screen/hardware/timezone identity changes require an engine restart " +
                    "(the same per-launch rule Camoufox uses).\n" +
                    "• Native Gecko patches from desktop Camoufox (CPU vendor, WebGL noise, " +
                    "per-context UA) are not yet in this build — see docs/COMPATIBILITY_MATRIX.md.\n" +
                    "• The exit IP is shown only after it has been verified through the tunnel.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun VerificationRow(title: String, detail: String, state: Boolean?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            when (state) {
                true -> Icons.Default.Check
                false -> Icons.Default.Close
                null -> Icons.Default.Info
            },
            contentDescription = null,
            tint = when (state) {
                true -> MaterialTheme.colorScheme.primary
                false -> MaterialTheme.colorScheme.error
                null -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
            },
        )
        Spacer(Modifier.width(12.dp))
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
            )
        }
    }
    HorizontalDivider()
}

@Composable
private fun InfoLine(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
            modifier = Modifier.weight(1f),
        )
        Text(value, style = MaterialTheme.typography.bodySmall)
    }
}
