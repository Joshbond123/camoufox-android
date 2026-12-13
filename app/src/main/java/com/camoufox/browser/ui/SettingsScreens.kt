package com.camoufox.browser.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.camoufox.browser.BrowserViewModel
import com.camoufox.browser.Screen
import com.camoufox.browser.fingerprint.FingerprintSettings

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsScaffold(
    title: String,
    viewModel: BrowserViewModel,
    content: @Composable () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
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
                .verticalScroll(rememberScrollState()),
            content = { content() },
        )
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 20.dp, end = 16.dp, bottom = 4.dp),
    )
}

@Composable
private fun NavRow(icon: ImageVector, title: String, subtitle: String? = null, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(modifier = Modifier.weight(1f).padding(start = 16.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                )
            }
        }
    }
}

@Composable
private fun ToggleRow(title: String, subtitle: String? = null, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                )
            }
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

// ----------------------------------------------------------------------
// Settings root
// ----------------------------------------------------------------------

@Composable
fun SettingsScreen(viewModel: BrowserViewModel) {
    SettingsScaffold("Settings", viewModel) {
        SectionHeader("Browsing")
        NavRow(Icons.Default.List, "History", onClick = { viewModel.navigate(Screen.History) })
        NavRow(Icons.Default.Star, "Bookmarks", onClick = { viewModel.navigate(Screen.Bookmarks) })
        NavRow(Icons.Default.DateRange, "Downloads", onClick = { viewModel.navigate(Screen.Downloads) })
        HorizontalDivider()

        SectionHeader("Privacy")
        NavRow(Icons.Default.Lock, "Fingerprint protection", "Identity, WebRTC, timezone", onClick = { viewModel.navigate(Screen.Fingerprint) })
        NavRow(Icons.Default.Info, "Privacy dashboard", "Verified protections", onClick = { viewModel.navigate(Screen.Dashboard) })
        NavRow(Icons.Default.Place, "Proton VPN", "Kill switch, leak protection", onClick = { viewModel.navigate(Screen.Vpn) })
        NavRow(Icons.Default.Info, "Tor & WARP tunnels", "Built-in Tor, free WARP, Tor over WARP", onClick = { viewModel.navigate(Screen.Privacy) })
        HorizontalDivider()

        SectionHeader("Engine")
        ToggleRow(
            title = "Desktop site mode (this tab)",
            subtitle = "Requests the desktop site and flips the viewport",
            checked = viewModel.addressBar.value.desktopMode,
        ) { viewModel.toggleDesktopMode() }
        NavRow(Icons.Default.Settings, "Restart engine", "Apply fingerprint identity changes", onClick = { viewModel.restartEngine() })
        HorizontalDivider()

        SectionHeader("About")
        NavRow(Icons.Default.Info, "About Camoufox Android", onClick = { viewModel.navigate(Screen.About) })
        Spacer(Modifier.height(24.dp))
    }
}

// ----------------------------------------------------------------------
// Fingerprint settings
// ----------------------------------------------------------------------

@Composable
fun FingerprintScreen(viewModel: BrowserViewModel) {
    val fp = viewModel.fingerprint
    var protection by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf(fp.protectionEnabled)
    }

    SettingsScaffold("Fingerprint protection", viewModel) {
        SectionHeader("Camoufox protection layer")
        ToggleRow(
            title = "Enable Camoufox protections",
            subtitle = "WebRTC hardening, debloat, GPC/DNT, stealth scripts",
            checked = protection,
        ) {
            fp.protectionEnabled = it
            viewModel.restartEngine()
        }

        SectionHeader("Identity")
        ToggleRow(
            title = "Desktop identity",
            subtitle = "Report a coherent desktop Firefox instead of this phone",
            checked = fp.identityMode == FingerprintSettings.IdentityMode.DESKTOP,
        ) {
            fp.identityMode = if (it) FingerprintSettings.IdentityMode.DESKTOP
            else FingerprintSettings.IdentityMode.DEVICE
            viewModel.restartEngine()
        }
        if (fp.identityMode == FingerprintSettings.IdentityMode.DESKTOP) {
            listOf(
                FingerprintSettings.DesktopPreset.WINDOWS to "Windows 10/11",
                FingerprintSettings.DesktopPreset.MACOS to "macOS",
                FingerprintSettings.DesktopPreset.LINUX to "Linux",
            ).forEach { (preset, label) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            fp.desktopPreset = preset
                            viewModel.restartEngine()
                        }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (fp.desktopPreset == preset) {
                        Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    } else {
                        Spacer(Modifier.padding(20.dp))
                    }
                    Text(label, modifier = Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge)
                }
            }
        }

        SectionHeader("Location consistency")
        ToggleRow(
            title = "Follow VPN location",
            subtitle = "Align timezone/locale with the VPN exit country",
            checked = fp.followVpnLocation,
        ) {
            fp.followVpnLocation = it
            viewModel.restartEngine()
        }

        SectionHeader("WebRTC")
        ToggleRow(
            title = "Block WebRTC entirely",
            subtitle = "Camoufox block_webrtc — no ICE candidates at all",
            checked = fp.webrtcPolicy == FingerprintSettings.WebrtcPolicy.DISABLED,
        ) {
            fp.webrtcPolicy = if (it) FingerprintSettings.WebrtcPolicy.DISABLED
            else FingerprintSettings.WebrtcPolicy.HARDENED
            viewModel.restartEngine()
        }
        ToggleRow(
            title = "Block local-network WebRTC candidates",
            subtitle = "LAN IPs never leave the browser",
            checked = fp.blockLocalNetworkWebrtc,
        ) {
            fp.blockLocalNetworkWebrtc = it
            viewModel.restartEngine()
        }

        SectionHeader("Extra")
        ToggleRow(
            title = "Firefox fingerprinting protection (ETP)",
            subtitle = "Stock noise on canvas/time — may break sites",
            checked = fp.stockFingerprintingProtection,
        ) {
            fp.stockFingerprintingProtection = it
            viewModel.restartEngine()
        }
        Spacer(Modifier.height(24.dp))
    }
}

// ----------------------------------------------------------------------
// About
// ----------------------------------------------------------------------

@Composable
fun AboutScreen(viewModel: BrowserViewModel) {
    SettingsScaffold("About", viewModel) {
        Column(Modifier.padding(16.dp)) {
            Text("Camoufox Android", style = MaterialTheme.typography.headlineSmall)
            Text(
                "Real Gecko engine (Firefox ${FingerprintSettings.ENGINE_FIREFOX_VERSION}) with " +
                    "Camoufox anti-fingerprinting techniques and Proton VPN.",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 8.dp),
            )
            HorizontalDivider(Modifier.padding(vertical = 16.dp))
            Text("Engine: org.mozilla.geckoview:geckoview-beta:159.0 (GeckoView)", style = MaterialTheme.typography.bodySmall)
            Text("VPN: Proton VPN WireGuard (official go backend)", style = MaterialTheme.typography.bodySmall)
            Text("Sources: daijro/camoufox, ProtonVPN/android-app, ProtonMail/protoncore_android", style = MaterialTheme.typography.bodySmall)
            Text(
                "Camoufox patches are MPL/GPL as applicable; Proton components are GPL-3.0.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}
