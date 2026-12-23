package com.caspianrz.octet.ui.navigation

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.caspianrz.octet.OctetApplication
import com.caspianrz.octet.notifications.DownloadNotifications
import org.json.JSONArray
import androidx.compose.ui.unit.dp
import com.caspianrz.octet.ui.add.AddScreen
import com.caspianrz.octet.ui.components.SecondaryText
import com.caspianrz.octet.ui.components.TextAction
import com.caspianrz.octet.ui.details.DetailsScreen
import com.caspianrz.octet.ui.details.TorrentFilesScreen
import com.caspianrz.octet.model.DownloadSource
import com.caspianrz.octet.model.Protocol
import com.caspianrz.octet.model.TorrentDetails
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.isActive
import com.caspianrz.octet.ui.downloads.DownloadsScreen
import com.caspianrz.octet.ui.settings.SettingsScreen
import com.caspianrz.octet.ui.theme.ScreenPadding

private enum class Screen { DOWNLOADS, ADD, DETAILS, FILES, SETTINGS }

@Composable
fun OctetApp(state: OctetState, model: OctetViewModel) {
    val context = LocalContext.current
    val notifications = (context.applicationContext as OctetApplication).notifications
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var notificationsEnabled by remember { mutableStateOf(DownloadNotifications.canPost(context)) }
    var actionError by rememberSaveable { mutableStateOf<String?>(null) }
    var permissionRequestedLocally by rememberSaveable { mutableStateOf(false) }
    fun refreshNotifications() {
        notificationsEnabled = DownloadNotifications.canPost(context)
        notifications.refresh()
    }
    DisposableEffect(lifecycle, notifications) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshNotifications()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val requestNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        refreshNotifications()
    }
    fun requestNotificationsOnce() {
        if (DownloadNotifications.permissionRequired(context) &&
            !permissionRequestedLocally && !model.state.value.notificationPermissionRequested
        ) {
            permissionRequestedLocally = true
            model.markNotificationPermissionRequested()
            requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    val manageNotifications: () -> Unit = {
        if (DownloadNotifications.permissionRequired(context) &&
            !permissionRequestedLocally && !model.state.value.notificationPermissionRequested
        ) {
            requestNotificationsOnce()
        } else {
            try {
                context.startActivity(DownloadNotifications.settingsIntent(context))
            } catch (_: ActivityNotFoundException) {
                actionError = "Open Android Settings to manage Octet's notifications."
            }
        }
    }
    fun persistFolder(uri: Uri): Boolean {
        return try {
            context.contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
            true
        } catch (_: RuntimeException) {
            actionError = "Octet could not keep permission to this folder. Choose a writable folder instead."
            false
        }
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null && persistFolder(uri)) model.setDestination(uri.toString())
    }
    val chooseDestination: () -> Unit = {
        try {
            if (!model.state.value.destinationSaving) folderPicker.launch(null)
        } catch (_: ActivityNotFoundException) {
            actionError = "No system folder picker is available."
        }
    }
    val publicDownloads = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
    val destinationLabel = resolvedDestinationLabel(state.destinationTree)
    // Only primitive saveable values are kept while the system picker is open.
    // The transfer is not enqueued until the destination dialog is confirmed.
    var pendingSource by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }
    var retryDestinationId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedDestination by rememberSaveable { mutableStateOf<String?>(null) }
    val pendingDestinationLabel = resolvedDestinationLabel(selectedDestination)
    fun dismissDestinationDialog() {
        pendingSource = null
        retryDestinationId = null
        selectedDestination = null
    }
    val taskFolderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null && (pendingSource != null || retryDestinationId != null) && persistFolder(uri)) {
            selectedDestination = uri.toString()
        }
    }
    fun hasDestinationPermission(tree: String?): Boolean {
        if (tree == null) return publicDownloads
        return try {
            val uri = Uri.parse(tree)
            context.contentResolver.persistedUriPermissions.any {
                it.uri == uri && it.isReadPermission && it.isWritePermission
            }
        } catch (_: RuntimeException) {
            false
        }
    }

    var screen by rememberSaveable { mutableStateOf(Screen.DOWNLOADS) }
    var history by rememberSaveable { mutableStateOf(false) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var advanced by rememberSaveable(selectedId) { mutableStateOf(false) }
    var details by remember(selectedId) { mutableStateOf<TorrentDetails?>(null) }
    val selected = state.downloads?.find { it.id == selectedId }
    val taskDestinationLabel = resolvedDestinationLabel(selected?.exportTreeUri)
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
                Screen.ADD -> AddScreen(
                    state.submitting || state.destinationSaving, state.incoming, back,
                    needsDestination = !publicDownloads,
                ) { source ->
                    pendingSource = arrayListOf(source.uri, source.name, source.protocol.name, source.selectFiles.toString())
                    retryDestinationId = null
                    selectedDestination = model.state.value.destinationTree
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
                        onRetryExport = {
                            if (!model.state.value.destinationSaving) model.retryExport(id)
                        },
                        destinationSaving = state.destinationSaving,
                        onChooseDestination = {
                            pendingSource = null
                            retryDestinationId = id
                            selectedDestination = selected?.exportTreeUri
                        },
                        onOpenExport = { rawUris ->
                            try {
                                val array = JSONArray(rawUris)
                                require(array.length() in 1..1000)
                                val uris = ArrayList<Uri>()
                                for (index in 0 until array.length()) {
                                    val uri = Uri.parse(array.getString(index))
                                    require(uri.scheme == "content" && !uri.authority.isNullOrBlank())
                                    uris.add(uri)
                                }
                                require(uris.isNotEmpty())
                                val intent = if (uris.size == 1) {
                                    Intent(Intent.ACTION_VIEW).apply {
                                        setDataAndType(uris.first(), context.contentResolver.getType(uris.first()) ?: "*/*")
                                        clipData = ClipData.newRawUri("Download", uris.first())
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                } else {
                                    Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                                        type = "*/*"
                                        putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                                        clipData = ClipData.newRawUri("Downloads", uris.first()).apply {
                                            uris.drop(1).forEach { addItem(ClipData.Item(it)) }
                                        }
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                }
                                context.startActivity(Intent.createChooser(intent, if (uris.size == 1) "Open file" else "Share files"))
                            } catch (_: ActivityNotFoundException) {
                                actionError = "No app is available to open or share these files."
                            } catch (_: SecurityException) {
                                actionError = "Octet no longer has access to these files. Open their saved location in Files."
                            } catch (_: IllegalArgumentException) {
                                actionError = "Open the saved location in Files to access these files."
                            } catch (_: org.json.JSONException) {
                                actionError = "The saved file information is unavailable."
                            } catch (_: RuntimeException) {
                                actionError = "The saved location could not be opened. Open it in Files instead."
                            }
                        },
                        destinationLabel = taskDestinationLabel,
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
                    destinationLabel = destinationLabel,
                    canResetDestination = state.destinationTree != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q,
                    onChooseDestination = chooseDestination,
                    onResetDestination = {
                        if (!model.state.value.destinationSaving) model.setDestination(null)
                    },
                    destinationSaving = state.destinationSaving,
                    needsDestination = state.destinationTree == null && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q,
                    notificationsEnabled = notificationsEnabled,
                    onManageNotifications = manageNotifications,
                )
            }
        }
        if (pendingSource != null || retryDestinationId != null) {
            val retrying = retryDestinationId != null
            AlertDialog(
                onDismissRequest = { dismissDestinationDialog() },
                title = { Text(if (retrying) "Choose a save destination" else "Where should this download be saved?") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        pendingSource?.getOrNull(1)?.let { SecondaryText(it) }
                        SecondaryText(if (retrying) "This changes the destination only for this download." else "This choice applies only to this download.")
                        Text(pendingDestinationLabel, style = MaterialTheme.typography.titleMedium)
                        if (!publicDownloads && selectedDestination == null) {
                            SecondaryText("Choose a folder to continue.")
                        }
                        if (publicDownloads && selectedDestination != null) {
                            TextAction("Use Downloads/Octet", { selectedDestination = null })
                        }
                        state.destinationTree?.takeIf { it != selectedDestination }?.let { suggested ->
                            TextAction("Use suggested folder", { selectedDestination = suggested })
                        }
                        TextAction(if (selectedDestination == null && !publicDownloads) "Choose folder" else "Choose another folder", {
                            try {
                                taskFolderPicker.launch(null)
                            } catch (_: ActivityNotFoundException) {
                                actionError = "No system folder picker is available."
                            }
                        })
                    }
                },
                tonalElevation = 0.dp,
                containerColor = MaterialTheme.colorScheme.surface,
                confirmButton = {
                    TextAction(
                        if (retrying) "Retry save" else "Start download",
                        {
                            val tree = selectedDestination
                            if (!hasDestinationPermission(tree)) {
                                actionError = "Octet cannot access this folder. Choose another destination."
                            } else {
                                val source = pendingSource?.let {
                                    DownloadSource(it[0], it[1], Protocol.valueOf(it[2]), it[3].toBoolean())
                                }
                                val retryId = retryDestinationId
                                dismissDestinationDialog()
                                if (retryId != null) {
                                    model.retryExportAt(retryId, tree)
                                } else if (source != null) {
                                    model.enqueue(source, tree) {
                                        if (source.protocol != Protocol.FTP) requestNotificationsOnce()
                                        if (screen == Screen.ADD) {
                                            model.clearIncoming()
                                            history = false
                                            screen = Screen.DOWNLOADS
                                        }
                                    }
                                }
                            }
                        },
                        enabled = !state.submitting && (publicDownloads || selectedDestination != null),
                    )
                },
                dismissButton = { TextAction("Cancel", { dismissDestinationDialog() }) },
            )
        }
        actionError?.let { message ->
            AlertDialog(
                onDismissRequest = { actionError = null },
                text = { Text(message) },
                tonalElevation = 0.dp,
                containerColor = MaterialTheme.colorScheme.surface,
                confirmButton = { TextAction("OK", { actionError = null }) },
            )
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


@Composable
private fun resolvedDestinationLabel(tree: String?): String {
    val context = LocalContext.current
    val fallback = if (tree != null) "Selected folder" else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        "Downloads/Octet"
    } else {
        "No folder selected"
    }
    val label by produceState(fallback, tree) {
        value = fallback
        if (tree != null) {
            val name = withContext(Dispatchers.IO) {
                try {
                    val uri = Uri.parse(tree)
                    val id = DocumentsContract.getTreeDocumentId(uri)
                    val document = DocumentsContract.buildDocumentUriUsingTree(uri, id)
                    context.contentResolver.query(
                        document, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null,
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { it.isNotBlank() } else null
                    }
                } catch (_: RuntimeException) {
                    null
                }
            }
            if (name != null) value = name
        }
    }
    return label
}
