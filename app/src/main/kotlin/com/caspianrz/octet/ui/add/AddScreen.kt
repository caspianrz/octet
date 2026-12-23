package com.caspianrz.octet.ui.add

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.caspianrz.octet.model.DownloadSource
import com.caspianrz.octet.model.Protocol
import com.caspianrz.octet.ui.components.PageHeader
import com.caspianrz.octet.ui.components.SecondaryText
import com.caspianrz.octet.ui.components.SectionDivider
import com.caspianrz.octet.ui.components.TextAction

@Composable
fun AddScreen(
    submitting: Boolean,
    incoming: DownloadSource?,
    onBack: () -> Unit,
    needsDestination: Boolean = false,
    destinationLabel: String = "",
    onStart: (DownloadSource) -> Unit,
) {
    var link by rememberSaveable(incoming?.uri) {
        mutableStateOf(incoming?.uri?.takeIf { it.startsWith("magnet:", true) }.orEmpty())
    }
    var torrentUri by rememberSaveable(incoming?.uri) {
        mutableStateOf(incoming?.uri?.takeIf { it.startsWith("content:") })
    }
    var selectFiles by rememberSaveable { mutableStateOf(false) }
    var displayName by rememberSaveable { mutableStateOf("") }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var showError by rememberSaveable { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            torrentUri = uri.toString()
            link = ""
            showError = false
        }
    }

    Column(
        Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        PageHeader("Add download", onBack)
        SecondaryText("Save destination · $destinationLabel")
        SecondaryText("You can change the destination in download details while the transfer is active.")
        if (needsDestination) {
            SecondaryText("Choose a shared folder in download details on this Android version. You can receive files now and save them later.")
        }
        OutlinedTextField(
            value = link,
            onValueChange = {
                link = it
                torrentUri = null
                showError = false
            },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("URL or magnet link") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            singleLine = true,
            isError = showError,
            enabled = !submitting,
        )
        if (showError) SecondaryText("Enter an HTTP, HTTPS or magnet link, or choose a torrent file.")
        TextAction("Choose torrent file", { picker.launch(arrayOf("application/x-bittorrent", "application/octet-stream")) }, !submitting)
        if (torrentUri != null) {
            SecondaryText("Torrent document selected")
            TextAction("Clear selection", { torrentUri = null }, !submitting)
        }
        SectionDivider()
        if (torrentUri != null || link.trimStart().startsWith("magnet:", true)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = selectFiles, onCheckedChange = { selectFiles = it }, enabled = !submitting)
                Text("Choose files before downloading")
            }
        }
        TextAction(if (advanced) "Hide advanced options" else "Advanced options", { advanced = !advanced })
        if (advanced) {
            OutlinedTextField(
                value = displayName,
                onValueChange = { displayName = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Fallback filename (optional)") },
                singleLine = true,
                enabled = !submitting,
            )
        }
        TextAction(
            label = if (submitting) "Queueing…" else "Start download",
            onClick = {
                val source = torrentUri?.let { DownloadSource(it, "Torrent document", Protocol.BITTORRENT) }
                    ?: DownloadSource.fromLink(link)
                if (source == null || source.protocol == Protocol.FTP) {
                    showError = true
                } else {
                    val name = displayName.trim().ifBlank { source.name }
                    onStart(source.copy(name = name, selectFiles = selectFiles && source.protocol == Protocol.BITTORRENT))
                }
            },
            enabled = !submitting,
        )
    }
}
