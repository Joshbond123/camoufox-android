package com.camoufox.browser.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.camoufox.browser.BrowserViewModel
import com.camoufox.browser.Screen
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ListScaffold(
    title: String,
    viewModel: BrowserViewModel,
    actions: @Composable () -> Unit = {},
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
                actions = { actions() },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding)) { content() }
    }
}

// ----------------------------------------------------------------------
// Tabs
// ----------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TabsScreen(viewModel: BrowserViewModel) {
    val tabs by viewModel.tabStates.collectAsState()
    val selectedId by viewModel.selectedTabId.collectAsState()

    ListScaffold(title = "Tabs", viewModel = viewModel, actions = {
        IconButton(onClick = { viewModel.newTab() }) {
            Icon(Icons.Default.Add, contentDescription = "New tab")
        }
    }) {
        LazyColumn(modifier = Modifier.fillMaxSize()) {
            items(tabs, key = { it.id }) { tab ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { viewModel.selectTab(tab.id) }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = tab.title.ifEmpty { tab.url.ifEmpty { "New tab" } },
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = buildString {
                                if (tab.isPrivate) append("Private · ")
                                append(tab.url)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (tab.id == selectedId) {
                        Text("●", color = MaterialTheme.colorScheme.primary)
                    }
                    IconButton(onClick = { viewModel.closeTab(tab.id) }) {
                        Icon(Icons.Default.Close, contentDescription = "Close tab")
                    }
                }
                HorizontalDivider()
            }
        }
    }
}

// ----------------------------------------------------------------------
// History
// ----------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(viewModel: BrowserViewModel) {
    val scope = rememberCoroutineScope()
    val entries = remember { androidx.compose.runtime.mutableStateListOf<com.camoufox.browser.data.HistoryEntry>() }
    val loaded = remember { androidx.compose.runtime.mutableStateOf(false) }

    androidx.compose.runtime.LaunchedEffect(loaded.value) {
        entries.clear()
        entries.addAll(viewModel.database.recentHistory(300))
        loaded.value = true
    }

    ListScaffold(title = "History", viewModel = viewModel, actions = {
        IconButton(onClick = {
            scope.launch {
                viewModel.database.clearHistory()
                entries.clear()
            }
        }) { Icon(Icons.Default.Delete, contentDescription = "Clear history") }
    }) {
        if (entries.isEmpty()) {
            Text(
                "No history yet",
                modifier = Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        LazyColumn(modifier = Modifier.fillMaxSize()) {
            items(entries, key = { it.id }) { entry ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            viewModel.navigateTo(entry.url)
                            viewModel.navigate(Screen.Browser)
                        }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    Text(
                        entry.title?.takeIf { it.isNotBlank() } ?: entry.url,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        entry.url,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                HorizontalDivider()
            }
        }
    }
}

// ----------------------------------------------------------------------
// Bookmarks
// ----------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookmarksScreen(viewModel: BrowserViewModel) {
    val scope = rememberCoroutineScope()
    val entries = remember { androidx.compose.runtime.mutableStateListOf<com.camoufox.browser.data.BookmarkEntry>() }
    val loaded = remember { androidx.compose.runtime.mutableStateOf(false) }

    androidx.compose.runtime.LaunchedEffect(loaded.value) {
        entries.clear()
        entries.addAll(viewModel.database.listBookmarks())
        loaded.value = true
    }

    ListScaffold(title = "Bookmarks", viewModel = viewModel) {
        if (entries.isEmpty()) {
            Text(
                "No bookmarks yet — tap the star in the address bar",
                modifier = Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        LazyColumn(modifier = Modifier.fillMaxSize()) {
            items(entries, key = { it.id }) { entry ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            viewModel.navigateTo(entry.url)
                            viewModel.navigate(Screen.Browser)
                        }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                ) {
                    Icon(Icons.Default.Star, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(
                            entry.title?.takeIf { it.isNotBlank() } ?: entry.url,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            entry.url,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = {
                        scope.launch {
                            viewModel.database.removeBookmark(entry.url)
                            entries.removeAll { it.id == entry.id }
                        }
                    }) {
                        Icon(Icons.Default.Close, contentDescription = "Remove bookmark")
                    }
                }
                HorizontalDivider()
            }
        }
    }
}

// ----------------------------------------------------------------------
// Downloads
// ----------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(viewModel: BrowserViewModel) {
    val entries = remember { androidx.compose.runtime.mutableStateListOf<com.camoufox.browser.data.DownloadEntry>() }
    val loaded = remember { androidx.compose.runtime.mutableStateOf(false) }

    androidx.compose.runtime.LaunchedEffect(loaded.value) {
        entries.clear()
        entries.addAll(viewModel.database.listDownloads())
        loaded.value = true
    }

    ListScaffold(title = "Downloads", viewModel = viewModel) {
        if (entries.isEmpty()) {
            Text(
                "No downloads yet",
                modifier = Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        LazyColumn(modifier = Modifier.fillMaxSize()) {
            items(entries, key = { it.id }) { entry ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    Row {
                        Icon(Icons.Default.List, contentDescription = null)
                        Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(entry.fileName, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                if (entry.finished) formatBytes(entry.bytes)
                                else "Downloading… ${formatBytes(entry.bytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                            )
                            Text(
                                entry.filePath,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                HorizontalDivider()
            }
        }
    }
}

internal fun formatBytes(bytes: Long): String = when {
    bytes >= 1_000_000 -> String.format("%.1f MB", bytes / 1_000_000.0)
    bytes >= 1_000 -> String.format("%.1f KB", bytes / 1_000.0)
    else -> "$bytes B"
}
