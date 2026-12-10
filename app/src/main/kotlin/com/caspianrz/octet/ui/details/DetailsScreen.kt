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
    onRemove: () -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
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
        Text("${download.state.label} · ${progressLabel(download.progress)}")
        TransferProgress(download.progress)
        val total = download.totalBytes?.let(::bytes) ?: "Unknown"
        SecondaryText("${bytes(download.downloadedBytes)} downloaded · $total total")
        SecondaryText("Download speed · ${bytes(download.downloadSpeed)}/s")
        download.error?.let { SecondaryText(it) }
        if (download.destination != null) SecondaryText("Saved in Octet’s app storage")
        download.remainingSeconds?.let { SecondaryText("Estimated time remaining · ${it.seconds}") }
        if (download.protocol == Protocol.BITTORRENT) {
            SectionDivider()
            Text("BitTorrent", style = MaterialTheme.typography.titleMedium)
            SecondaryText("Upload speed · ${bytes(download.uploadSpeed)}/s")
            SecondaryText("Uploaded · ${bytes(download.uploadedBytes)}")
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
            TextAction("Remove", { confirmRemove = true })
        }
        if (confirmRemove) {
            AlertDialog(
                onDismissRequest = { confirmRemove = false },
                title = { Text("Remove download?") },
                text = { Text("This removes ${download.displayName} from the list.") },
                tonalElevation = 0.dp,
                containerColor = MaterialTheme.colorScheme.surface,
                confirmButton = {
                    TextAction("Remove", {
                        confirmRemove = false
                        onRemove()
                    })
                },
                dismissButton = { TextAction("Cancel", { confirmRemove = false }) },
            )
        }
    }
}
