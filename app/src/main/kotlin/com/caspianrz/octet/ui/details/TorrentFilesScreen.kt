package com.caspianrz.octet.ui.details

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.caspianrz.octet.model.FilePriority
import com.caspianrz.octet.model.TorrentFile
import com.caspianrz.octet.ui.components.PageHeader
import com.caspianrz.octet.ui.components.SecondaryText
import com.caspianrz.octet.ui.components.TextAction
import com.caspianrz.octet.ui.components.bytes

@Composable
fun TorrentFilesScreen(
    files: List<TorrentFile>,
    onBack: () -> Unit,
    onSave: (Map<Int, FilePriority>) -> Unit,
) {
    var directory by rememberSaveable { mutableStateOf("") }
    val changes = remember { mutableStateMapOf<Int, FilePriority>() }
    val prefix = if (directory.isEmpty()) "" else "$directory/"
    val visible = remember(files, prefix) { files.filter { it.path.startsWith(prefix) } }
    val folders = remember(visible, prefix) {
        visible.filter { '/' in it.path.removePrefix(prefix) }
            .groupBy { it.path.removePrefix(prefix).substringBefore('/') }
    }
    val leaves = remember(visible, prefix) { visible.filter { '/' !in it.path.removePrefix(prefix) } }
    val selectedBytes = files.sumOf { if ((changes[it.index] ?: it.priority) == FilePriority.SKIP) 0L else it.size }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PageHeader("Torrent files", onBack)
        if (directory.isNotEmpty()) TextAction("Up from ${directory.substringAfterLast('/')}", {
            directory = directory.substringBeforeLast('/', "")
        })
        if (files.isEmpty()) {
            SecondaryText("Waiting for torrent metadata")
        } else {
            SecondaryText("${bytes(selectedBytes)} selected")
            TextAction("Select all in this folder", {
                visible.forEach { changes[it.index] = FilePriority.NORMAL }
            })
            TextAction("Skip all in this folder", {
                visible.forEach { changes[it.index] = FilePriority.SKIP }
            })
            TextAction("Apply file selection", { onSave(changes.toMap()) }, changes.isNotEmpty())
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(folders.keys.toList(), key = { "folder-$it" }) { name ->
                    TextAction("Open $name", { directory = prefix + name })
                }
                items(leaves, key = { it.index }) { file ->
                    Column(Modifier.fillMaxWidth()) {
                        Text(file.path.substringAfterLast('/'))
                        SecondaryText("${bytes(file.downloaded)} of ${bytes(file.size)}")
                        PriorityMenu(changes[file.index] ?: file.priority) { changes[file.index] = it }
                    }
                }
            }
        }
    }
}

@Composable
private fun PriorityMenu(priority: FilePriority, onPriority: (FilePriority) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    TextAction("Priority · ${priority.label}", { expanded = true })
    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
        FilePriority.entries.forEach { option ->
            DropdownMenuItem(text = { Text(option.label) }, onClick = {
                onPriority(option)
                expanded = false
            })
        }
    }
}
