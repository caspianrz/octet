package com.caspianrz.octet.ui.details

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.caspianrz.octet.model.Download
import com.caspianrz.octet.model.DownloadState
import com.caspianrz.octet.model.Protocol
import com.caspianrz.octet.model.TorrentDetails
import com.caspianrz.octet.model.TorrentSettings
import com.caspianrz.octet.engine.TransferUpdate
import com.caspianrz.octet.ui.settings.SeedingFields
import androidx.compose.ui.platform.LocalLocale
import com.caspianrz.octet.ui.components.PageHeader
import com.caspianrz.octet.ui.components.SecondaryText
import com.caspianrz.octet.ui.components.SectionDivider
import com.caspianrz.octet.ui.components.TextAction
import com.caspianrz.octet.ui.components.TransferProgress
import com.caspianrz.octet.ui.components.bytes
import com.caspianrz.octet.ui.components.progressLabel
import kotlin.time.Duration.Companion.seconds

@Composable
fun DetailsScreen(
    download: Download?,
    loading: Boolean,
    onBack: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRemove: (Boolean) -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onRetryExport: () -> Unit = {},
    onChooseDestination: () -> Unit = {},
    onChangeDestination: () -> Unit = {},
    canUsePublicDestination: Boolean = false,
    onUsePublicDestination: () -> Unit = {},
    onRetryExportPublic: () -> Unit = {},
    onOpenExport: (String) -> Unit = {},
    destinationLabel: String = "",
    destinationSaving: Boolean = false,
    torrent: TorrentDetails? = null,
    statistics: TransferUpdate? = null,
    advanced: Boolean = false,
    torrentSettings: TorrentSettings = TorrentSettings(),
    onAdvanced: () -> Unit = {},
    onFiles: () -> Unit = {},
    onRecheck: () -> Unit = {},
    onReannounce: () -> Unit = {},
    onTorrentOptions: (Boolean, TorrentSettings) -> Unit = { _, _ -> },
) {
    var confirmRemove by rememberSaveable { mutableStateOf(false) }
    Column(
        Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PageHeader(download?.displayName ?: "Download details", onBack)
        if (download == null) {
            SecondaryText(if (loading) "Waiting for download" else "Download unavailable")
            return@Column
        }
        SecondaryText(if (download.isSimulated) "Simulated transfer · ${download.protocol.label}" else download.protocol.label)
        val transferLabel = if (!download.isSimulated && download.state == DownloadState.COMPLETED &&
            download.exportStatus != "SAVED") "Received" else download.state.label
        Text("$transferLabel · ${progressLabel(download.progress)}")
        TransferProgress(download.progress)
        val total = download.totalBytes?.let(::bytes) ?: "Unknown"
        val totalLabel = if (download.protocol == Protocol.BITTORRENT) "selected" else "total"
        SecondaryText("${bytes(download.downloadedBytes)} downloaded · $total $totalLabel")
        SecondaryText("Download speed · ${bytes(download.downloadSpeed)}/s")
        download.error?.let { SecondaryText(it) }
        if (!download.isSimulated) {
            when (download.exportStatus) {
                "SAVED" -> {
                    SecondaryText("Saved to ${download.exportLocation ?: "your selected folder"}")
                    download.exportUris?.let { raw ->
                        val fileCount = runCatching { org.json.JSONArray(raw).length() }.getOrDefault(0)
                        if (fileCount in 1..1000) TextAction(
                            if (fileCount == 1) "Open file" else "Share files",
                            { onOpenExport(raw) },
                        )
                        if (fileCount > 1000) SecondaryText("Find the exported files in the saved folder.")
                    }
                }
                "PENDING", "SAVING" -> SecondaryText("Transfer received · saving to $destinationLabel")
                "FAILED" -> {
                    Text("Could not save files")
                    SecondaryText(download.exportError ?: "Retry the save or choose a writable destination.")
                    SecondaryText("Octet does not delete private source files when a save fails.")
                    SecondaryText("Retry destination · $destinationLabel")
                    if (destinationSaving) SecondaryText("Updating destination…")
                    TextAction("Choose another folder and retry", onChooseDestination, !destinationSaving)
                    if (canUsePublicDestination) {
                        TextAction("Use Downloads/Octet and retry", onRetryExportPublic, !destinationSaving)
                    }
                    TextAction("Retry save", onRetryExport, !destinationSaving)
                }
                else -> {
                    SecondaryText("Save destination · $destinationLabel")
                    if (download.state == DownloadState.COMPLETED || download.state == DownloadState.SEEDING) {
                        SecondaryText("Received in Octet’s storage · not yet saved to a shared folder")
                        SecondaryText("Waiting for Octet to prepare the save.")
                    } else if (!download.state.isHistory && download.state != DownloadState.FINALIZING) {
                        TextAction("Change save folder", onChangeDestination, !destinationSaving)
                        if (canUsePublicDestination) {
                            TextAction("Use Downloads/Octet", onUsePublicDestination, !destinationSaving)
                        }
                        if (download.destination != null) {
                            SecondaryText("Working files are in Octet’s private storage")
                        }
                    }
                }
            }
        }
        download.remainingSeconds?.let { SecondaryText("Estimated time remaining · ${it.seconds}") }
        if (download.protocol == Protocol.BITTORRENT) {
            SectionDivider()
            Text("BitTorrent", style = MaterialTheme.typography.titleMedium)
            SecondaryText("Upload speed · ${bytes(download.uploadSpeed)}/s")
            SecondaryText("Uploaded · ${bytes(download.uploadedBytes)}")
        }
        val realTorrent = download.protocol == Protocol.BITTORRENT && !download.isSimulated
        if (realTorrent && statistics != null) {
            SecondaryText("${statistics.peers} connected peers · ${statistics.seeds} seeds")
            statistics.ratio?.let { SecondaryText("Share ratio · ${String.format(LocalLocale.current.platformLocale, "%.2f", it)}") }
        }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when {
                !download.isSimulated && download.state == DownloadState.FAILED -> TextAction("Retry", onRetry)
                download.state == DownloadState.PAUSED -> TextAction("Resume", onResume)
                download.state.canPause -> TextAction("Pause", onPause)
            }
            if (!download.isSimulated && !download.state.isHistory && download.state != DownloadState.FINALIZING) {
                TextAction("Cancel download", onCancel)
            }
            if (realTorrent && !download.state.isHistory) TextAction("Choose files", onFiles, torrent?.files?.isNotEmpty() == true)
            TextAction("Remove", { confirmRemove = true }, download.exportStatus != "PENDING" && download.exportStatus != "SAVING")
        }
        if (realTorrent && !download.state.isHistory) {
            TextAction(if (advanced) "Hide advanced details" else "Advanced details", onAdvanced)
            if (advanced && torrent != null) {
                if (torrent.v1.isNotBlank()) SecondaryText("v1 hash · ${torrent.v1}")
                if (torrent.v2.isNotBlank()) SecondaryText("v2 hash · ${torrent.v2}")
                if (torrent.pieces > 0) SecondaryText("${torrent.pieces} pieces · ${bytes(torrent.pieceSize.toLong())} per piece")
                if (torrent.privateTorrent) SecondaryText("Private torrent")
                TextAction("Recheck files", onRecheck, torrent.pieces > 0)
                TextAction("Reannounce to trackers", onReannounce, torrent.trackers.isNotEmpty())
                if (torrent.trackers.isNotEmpty()) {
                    Text("Trackers", style = MaterialTheme.typography.titleMedium)
                    torrent.trackers.forEach { SecondaryText(it) }
                }
                if (torrent.peers.isNotEmpty()) {
                    Text("Connected peers", style = MaterialTheme.typography.titleMedium)
                    SecondaryText("Peers and trackers may see your public IP address.")
                    torrent.peers.forEach { peer ->
                        SecondaryText("${peer.address} · ${peer.client} · ↓ ${bytes(peer.downloadRate)}/s · ↑ ${bytes(peer.uploadRate)}/s" +
                            if (peer.encrypted) " · Encrypted" else "")
                    }
                }
                TextAction(if (torrent.sequential) "Disable sequential download" else "Enable sequential download", {
                    onTorrentOptions(!torrent.sequential, torrentSettings)
                })
                SeedingFields(torrentSettings, "Apply seeding options") {
                    onTorrentOptions(torrent.sequential, it)
                }
            }
        }
        if (confirmRemove) {
            AlertDialog(
                onDismissRequest = { confirmRemove = false },
                title = { Text("Remove download?") },
                text = { Text("This removes ${download.displayName} from the list. Files saved to a shared folder remain there.") },
                tonalElevation = 0.dp,
                containerColor = MaterialTheme.colorScheme.surface,
                confirmButton = {
                    TextAction("Remove", {
                        confirmRemove = false
                        onRemove(false)
                    })
                    if (realTorrent && download.destination != null) {
                        TextAction("Remove and delete private files", {
                            confirmRemove = false
                            onRemove(true)
                        })
                    }
                },
                dismissButton = { TextAction("Cancel", { confirmRemove = false }) },
            )
        }
    }
}
