package com.caspianrz.octet.ui.downloads

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.caspianrz.octet.model.Download
import com.caspianrz.octet.model.DownloadState
import com.caspianrz.octet.ui.components.PageTitle
import com.caspianrz.octet.ui.components.SecondaryText
import com.caspianrz.octet.ui.components.SectionDivider
import com.caspianrz.octet.ui.components.TextAction
import com.caspianrz.octet.ui.components.TransferProgress
import com.caspianrz.octet.ui.components.bytes
import com.caspianrz.octet.ui.components.progressLabel
import com.caspianrz.octet.ui.components.speeds
import com.caspianrz.octet.ui.theme.TouchTarget

@Composable
fun DownloadsScreen(
    downloads: List<Download>?,
    history: Boolean,
    onTab: (Boolean) -> Unit,
    onAdd: () -> Unit,
    onSettings: () -> Unit,
    onDetails: (String) -> Unit,
) {
    val (active, archived) = downloads.orEmpty().partition {
        !it.state.isHistory || it.exportStatus == "PENDING" || it.exportStatus == "SAVING"
    }
    val shown = if (history) archived else active
    LazyColumn {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                PageTitle("octet")
                SecondaryText("${active.size} active")
                val rate = active.sumOf { if (it.isSimulated) 0L else it.downloadSpeed }
                if (rate > 0) SecondaryText("${bytes(rate)}/s")
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TextAction("Add", onAdd)
                    TextAction("Settings", onSettings)
                }
                Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    DownloadTab("Active", !history) { onTab(false) }
                    DownloadTab("History", history) { onTab(true) }
                }
                SectionDivider()
            }
        }
        if (downloads == null) {
            item { SecondaryText("Waiting for downloads") }
        } else if (shown.isEmpty()) {
            item {
                Column(Modifier.padding(vertical = 16.dp)) {
                    SecondaryText(if (history) "No download history" else "No active downloads")
                }
            }
        }
        items(shown, key = { it.id }) { download ->
            Column(
                Modifier.fillMaxWidth().heightIn(min = TouchTarget)
                    .clickable(role = Role.Button) { onDetails(download.id) }
                    .padding(vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(download.displayName, style = MaterialTheme.typography.titleMedium)
                val label = if (download.isSimulated) "Simulated · " else ""
                val transferLabel = if (!download.isSimulated && download.state == DownloadState.COMPLETED &&
                    download.exportStatus != "SAVED") "Received" else download.state.label
                SecondaryText("$label$transferLabel · ${progressLabel(download.progress)}")
                if (!download.isSimulated) {
                    when (download.exportStatus) {
                        "SAVED" -> SecondaryText("Saved to ${download.exportLocation ?: "shared storage"}")
                        "PENDING", "SAVING" -> SecondaryText("Saving files…")
                        "FAILED" -> SecondaryText("Save failed · open details to retry")
                        else -> if (download.state == DownloadState.COMPLETED || download.state == DownloadState.SEEDING) {
                            SecondaryText("Not yet saved to a shared folder")
                        }
                    }
                }
                if (download.isSimulated) {
                    SecondaryText(speeds(download.downloadSpeed, download.uploadSpeed))
                } else if (download.state == DownloadState.SEEDING) {
                    SecondaryText("${bytes(download.uploadSpeed)}/s upload")
                } else if (download.downloadSpeed > 0) {
                    SecondaryText("${bytes(download.downloadSpeed)}/s")
                }
                TransferProgress(download.progress)
            }
            SectionDivider()
        }
    }
}

@Composable
private fun DownloadTab(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.heightIn(min = TouchTarget).selectable(selected, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = if (selected) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
            color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
