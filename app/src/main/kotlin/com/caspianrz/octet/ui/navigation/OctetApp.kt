package com.caspianrz.octet.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.caspianrz.octet.ui.add.AddScreen
import com.caspianrz.octet.ui.components.TextAction
import com.caspianrz.octet.ui.details.DetailsScreen
import com.caspianrz.octet.ui.details.TorrentFilesScreen
import com.caspianrz.octet.model.Protocol
import com.caspianrz.octet.model.TorrentDetails
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import com.caspianrz.octet.ui.downloads.DownloadsScreen
import com.caspianrz.octet.ui.settings.SettingsScreen
import com.caspianrz.octet.ui.theme.ScreenPadding

private enum class Screen { DOWNLOADS, ADD, DETAILS, FILES, SETTINGS }

@Composable
fun OctetApp(state: OctetState, model: OctetViewModel) {
    var screen by rememberSaveable { mutableStateOf(Screen.DOWNLOADS) }
    var history by rememberSaveable { mutableStateOf(false) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var advanced by rememberSaveable(selectedId) { mutableStateOf(false) }
    var details by remember(selectedId) { mutableStateOf<TorrentDetails?>(null) }
    val selected = state.downloads?.find { it.id == selectedId }
    val isTorrent = selected?.let { it.protocol == Protocol.BITTORRENT && !it.isSimulated } == true
    LaunchedEffect(state.incoming) {
        if (state.incoming != null) screen = Screen.ADD
    }
    LaunchedEffect(selectedId, isTorrent, screen, advanced) {
        val id = selectedId
        if (id != null && isTorrent && (screen == Screen.DETAILS || screen == Screen.FILES)) {
            while (isActive) {
                details = model.torrentDetails(id, screen == Screen.DETAILS && advanced)
                delay(if (details == null) 350 else 1250)
            }
        }
    }
    val back: () -> Unit = {
        if (!state.submitting) {
            if (screen == Screen.ADD) model.clearIncoming()
            screen = if (screen == Screen.FILES) Screen.DETAILS else Screen.DOWNLOADS
        }
    }

    BackHandler(enabled = screen != Screen.DOWNLOADS, onBack = back)
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()
                .padding(ScreenPadding),
        ) {
            when (screen) {
                Screen.DOWNLOADS -> DownloadsScreen(
                    downloads = state.downloads,
                    history = history,
                    onTab = { history = it },
                    onAdd = { screen = Screen.ADD },
                    onSettings = { screen = Screen.SETTINGS },
                    onDetails = {
                        selectedId = it
                        screen = Screen.DETAILS
                    },
                )
                Screen.ADD -> AddScreen(state.submitting, state.incoming, back) { source ->
                    model.enqueue(source) {
                        if (screen == Screen.ADD) {
                            model.clearIncoming()
                            history = false
                            screen = Screen.DOWNLOADS
                        }
                    }
                }
                Screen.DETAILS -> {
                    val id = requireNotNull(selectedId)
                    DetailsScreen(
                        download = selected,
                        loading = state.downloads == null,
                        onBack = back,
                        onPause = { model.pause(id) },
                        onResume = { model.resume(id) },
                        onCancel = { model.cancel(id) },
                        onRetry = { model.retry(id) },
                        torrent = details,
                        statistics = state.torrentStatistics[id],
                        advanced = advanced,
                        torrentSettings = state.torrentSettings,
                        onAdvanced = { advanced = !advanced },
                        onFiles = { screen = Screen.FILES },
                        onRecheck = { model.recheck(id) },
                        onReannounce = { model.reannounce(id) },
                        onTorrentOptions = { sequential, options -> model.torrentOptions(id, sequential, options) },
                        onRemove = { deleteFiles ->
                            model.remove(id, deleteFiles) {
                                if (screen == Screen.DETAILS && selectedId == id) back()
                            }
                        },
                    )
                }
                Screen.FILES -> TorrentFilesScreen(details?.files.orEmpty(), back) { priorities ->
                    selectedId?.let { model.priorities(it, priorities, back) }
                }
                Screen.SETTINGS -> SettingsScreen(
                    state.appearance, state.engineVersion, back, model::setAppearance,
                    state.torrentSettings, model::setTorrentSettings, state.wifiOnly, model::setWifiOnly,
                )
            }
        }
        state.error?.let { message ->
            AlertDialog(
                onDismissRequest = model::dismissError,
                text = { Text(message) },
                tonalElevation = 0.dp,
                containerColor = MaterialTheme.colorScheme.surface,
                confirmButton = { TextAction("OK", model::dismissError) },
            )
        }
    }
}
