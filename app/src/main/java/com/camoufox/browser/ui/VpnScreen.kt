package com.camoufox.browser.ui

import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.camoufox.browser.BrowserViewModel
import com.camoufox.browser.MainActivity
import com.camoufox.browser.Screen
import com.camoufox.browser.vpn.ProtonApi
import com.camoufox.browser.vpn.VpnState
import kotlinx.coroutines.launch

/**
 * Proton VPN screen: SRP login (with 2FA prompt), quick connect, server
 * picker, kill switch and live connection status.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VpnScreen(activity: MainActivity, viewModel: BrowserViewModel) {
    val vpnState by viewModel.vpnState.collectAsState()
    val killSwitch by viewModel.killSwitch.collectAsState()
    val loggedIn = remember(vpnState) { viewModel.vpn.isLoggedIn }

    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var totp by remember { mutableStateOf("") }
    var needTotp by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val servers = remember { mutableStateListOfCompat<ProtonApi.LogicalServer>() }
    var serversLoaded by remember { mutableStateOf(false) }

    LaunchedEffect(loggedIn) {
        if (loggedIn && !serversLoaded) {
            runCatching { viewModel.vpn.api.getLogicals() }.onSuccess {
                servers.clear()
                servers.addAll(it.filter { s -> s.domains.isNotEmpty() })
                serversLoaded = true
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Proton VPN") },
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
            if (!loggedIn) {
                Text("Sign in to Proton VPN", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text("Proton username or email") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                )
                if (needTotp) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = totp,
                        onValueChange = { totp = it },
                        label = { Text("Two-factor code") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                }
                error?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = {
                        busy = true
                        error = null
                        scope.launch {
                            val outcome = viewModel.vpn.login(
                                username.trim(),
                                password.toByteArray(Charsets.UTF_8),
                                totp.takeIf { needTotp && it.isNotBlank() },
                            )
                            busy = false
                            when (outcome) {
                                is com.camoufox.browser.vpn.VpnController.LoginOutcome.Success -> {
                                    needTotp = false
                                    totp = ""
                                    error = null
                                }
                                com.camoufox.browser.vpn.VpnController.LoginOutcome.NeedSecondFactor -> {
                                    needTotp = true
                                    error = null
                                }
                                is com.camoufox.browser.vpn.VpnController.LoginOutcome.Error ->
                                    error = outcome.message
                            }
                        }
                    },
                    enabled = !busy && username.isNotBlank() && password.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (busy) {
                        CircularProgressIndicator(modifier = Modifier.height(18.dp).width(18.dp), strokeWidth = 2.dp)
                    } else {
                        Text(if (needTotp) "Verify" else "Sign in")
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "Credentials are stored encrypted with the Android Keystore and " +
                        "exchanged only with api.proton.me over pinned TLS.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                )
            } else {
                // ---- Status -------------------------------------------------
                VpnStatusCard(vpnState)
                Spacer(Modifier.height(12.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Kill switch", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Keep blocking traffic if the tunnel drops (WireGuard blocking mode + auto-reconnect)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                        )
                    }
                    Switch(checked = killSwitch, onCheckedChange = { viewModel.setKillSwitch(it) })
                }
                Spacer(Modifier.height(12.dp))

                when (vpnState) {
                    is VpnState.Connected -> OutlinedButton(
                        onClick = { viewModel.disconnectVpn() },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Disconnect") }

                    is VpnState.Connecting -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.height(18.dp).width(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text((vpnState as VpnState.Connecting).phase)
                    }

                    else -> Button(
                        onClick = { activity.requestVpnConnect(null) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Quick connect") }
                }

                (vpnState as? VpnState.Failed)?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it.reason, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }

                if (serversLoaded && servers.isNotEmpty()) {
                    Spacer(Modifier.height(16.dp))
                    Text("Servers", style = MaterialTheme.typography.titleSmall)
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    servers.forEach { server ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { activity.requestVpnConnect(server.id) }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("${server.name} · ${server.exitCountry}", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    server.city ?: "",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                                )
                            }
                            if (server.tier == 0) Text("Free", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))
                OutlinedButton(
                    onClick = {
                        scope.launch { viewModel.vpn.logout() }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Sign out") }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun VpnStatusCard(state: VpnState) {
    val (title, detail) = when (state) {
        is VpnState.Disconnected -> "Disconnected" to "Traffic uses your normal network"
        is VpnState.Connecting -> "Connecting…" to state.phase
        is VpnState.Connected -> "Connected" to buildString {
            append(state.serverName)
            append(" · ")
            append(state.country)
            state.city?.let { append(" · ").append(it) }
            state.exitIp?.let { append("\nExit IP: ").append(it) }
                ?: append("\nVerifying exit IP…")
        }
        is VpnState.Disconnecting -> "Disconnecting…" to ""
        is VpnState.Failed -> "Error" to state.reason
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Default.Lock,
                contentDescription = null,
                tint = if (state is VpnState.Connected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
            )
            Spacer(Modifier.width(8.dp))
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (state is VpnState.Connected) {
                Spacer(Modifier.width(8.dp))
                Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            }
        }
        if (detail.isNotEmpty()) {
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

private fun <T> mutableStateListOfCompat(): androidx.compose.runtime.snapshots.SnapshotStateList<T> =
    androidx.compose.runtime.mutableStateListOf()
