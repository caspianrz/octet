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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.caspianrz.octet.ui.add.AddScreen
import com.caspianrz.octet.ui.components.TextAction
import com.caspianrz.octet.ui.details.DetailsScreen
import com.caspianrz.octet.ui.downloads.DownloadsScreen
import com.caspianrz.octet.ui.settings.SettingsScreen
import com.caspianrz.octet.ui.theme.ScreenPadding

private enum class Screen { DOWNLOADS, ADD, DETAILS, SETTINGS }

@Composable
fun OctetApp(state: OctetState, model: OctetViewModel) {
    var screen by rememberSaveable { mutableStateOf(Screen.DOWNLOADS) }
    var history by rememberSaveable { mutableStateOf(false) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    val back = {
        if (!state.submitting) screen = Screen.DOWNLOADS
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
                Screen.ADD -> AddScreen(state.submitting, back) { source ->
                    model.enqueue(source) {
                        if (screen == Screen.ADD) {
                            history = false
                            screen = Screen.DOWNLOADS
                        }
                    }
                }
                Screen.DETAILS -> {
                    val id = requireNotNull(selectedId)
                    DetailsScreen(
                        download = state.downloads?.find { it.id == id },
                        loading = state.downloads == null,
                        onBack = back,
                        onPause = { model.pause(id) },
                        onResume = { model.resume(id) },
                        onCancel = { model.cancel(id) },
                        onRetry = { model.retry(id) },
                        onRemove = {
                            model.remove(id) {
                                if (screen == Screen.DETAILS && selectedId == id) back()
                            }
                        },
                    )
                }
                Screen.SETTINGS -> SettingsScreen(
                    state.appearance, state.engineVersion, back, model::setAppearance,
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
