package com.camoufox.browser.ui

import android.annotation.SuppressLint
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.camoufox.browser.BrowserViewModel
import com.camoufox.browser.MainActivity
import com.camoufox.browser.Screen
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView

/**
 * Main browser surface: address bar, GeckoView viewport, bottom toolbar and
 * the find-in-page bar. The GeckoView widget attaches the selected tab's
 * session and swaps when the selection changes.
 */
@Composable
fun BrowserScreen(activity: MainActivity, viewModel: BrowserViewModel) {
    val address by viewModel.addressBar.collectAsState()
    val selectedId by viewModel.selectedTabId.collectAsState()
    val bookmarked by viewModel.bookmarked.collectAsState()
    val find by viewModel.findState.collectAsState()

    val selectedSession: GeckoSession? = selectedId?.let { id -> viewModel.tabs.sessionFor(id) }

    Column(modifier = Modifier.fillMaxSize()) {
        // ---- Address bar ------------------------------------------------
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (address.focused) {
                IconButton(onClick = { viewModel.onAddressFocus(false) }) {
                    Icon(Icons.Default.ArrowBack, contentDescription = "Close keyboard")
                }
            } else {
                IconButton(onClick = { viewModel.navigate(Screen.Tabs) }) {
                    Icon(Icons.Default.List, contentDescription = "Tabs")
                }
            }

            OutlinedTextField(
                value = address.text,
                onValueChange = { viewModel.onAddressChange(it) },
                modifier = Modifier.weight(1f),
                singleLine = true,
                placeholder = { Text("Search or enter address") },
                leadingIcon = {
                    Icon(
                        if (address.secure && !address.focused) Icons.Default.Lock
                        else Icons.Default.Search,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { viewModel.navigateTo(address.text) }),
                textStyle = MaterialTheme.typography.bodyMedium,
            )

            if (address.focused) {
                IconButton(onClick = { viewModel.navigateTo(address.text) }) {
                    Icon(Icons.Default.Search, contentDescription = "Go")
                }
            } else {
                IconButton(onClick = { viewModel.toggleBookmark() }) {
                    Icon(
                        Icons.Default.Star,
                        contentDescription = "Bookmark",
                        tint = if (bookmarked) Color(0xFFFFB300)
                        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f),
                    )
                }
                IconButton(onClick = { viewModel.navigate(Screen.Settings) }) {
                    Icon(Icons.Default.Settings, contentDescription = "Settings")
                }
            }
        }

        if (address.loading) {
            LinearProgressIndicator(
                progress = { address.progress / 100f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp),
            )
        } else {
            Spacer(Modifier.height(3.dp))
        }

        // ---- Find bar ---------------------------------------------------
        find?.let { state ->
            if (state.visible) {
                FindBar(
                    state = state,
                    onClose = { viewModel.closeFind() },
                    onQuery = { viewModel.onFindQuery(it) },
                    onNext = { viewModel.findNext(false) },
                    onPrev = { viewModel.findNext(true) },
                )
            }
        }

        // ---- Gecko viewport ---------------------------------------------
        Box(modifier = Modifier
            .weight(1f)
            .fillMaxWidth()) {
            GeckoViewport(viewModel = viewModel, sessionId = selectedId, session = selectedSession)

            if (address.isPrivate) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .background(Color(0x336A1B9A))
                        .height(3.dp),
                )
            }
        }

        // ---- Bottom toolbar ---------------------------------------------
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ToolbarButton(Icons.Default.ArrowBack, "Back", enabled = address.canGoBack) { viewModel.goBack() }
            ToolbarButton(Icons.Default.Refresh, if (address.loading) "Stop" else "Reload") {
                if (address.loading) viewModel.stop() else viewModel.reload()
            }
            ToolbarButton(Icons.Default.Search, "Find in page") { viewModel.openFind() }
            ToolbarButton(Icons.Default.Info, "Privacy dashboard") { viewModel.navigate(Screen.Dashboard) }
            Spacer(Modifier.weight(1f))
            Text(
                text = address.title.ifEmpty { address.url },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier
                    .padding(horizontal = 8.dp)
                    .weight(1f, fill = false),
            )
            ToolbarButton(Icons.Default.Add, "New tab") { viewModel.newTab() }
            ToolbarButton(Icons.Default.List, "Tabs") { viewModel.navigate(Screen.Tabs) }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun GeckoViewport(
    viewModel: BrowserViewModel,
    sessionId: String?,
    session: GeckoSession?,
) {
    AndroidView(
        factory = { context ->
            GeckoView(context).apply {
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                session?.let { setSession(it) }
            }
        },
        update = { view ->
            val current = view.session
            if (session != null && current !== session) {
                view.releaseSession()
                view.setSession(session)
            }
        },
        onRelease = { view -> view.releaseSession() },
    )
}

@Composable
private fun ToolbarButton(
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    IconButton(onClick = onClick, enabled = enabled) {
        Icon(
            icon,
            contentDescription = contentDescription,
            tint = if (enabled) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f),
        )
    }
}
