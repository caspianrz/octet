package com.caspianrz.octet.ui.settings

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import com.caspianrz.octet.model.TorrentSettings
import com.caspianrz.octet.ui.components.TextAction
import com.caspianrz.octet.ui.theme.TouchTarget

@Composable
internal fun TorrentSettingsFields(settings: TorrentSettings, onSave: (TorrentSettings) -> Unit) {
    var dht by rememberSaveable(settings.dht) { mutableStateOf(settings.dht) }
    var pex by rememberSaveable(settings.pex) { mutableStateOf(settings.pex) }
    var lsd by rememberSaveable(settings.lsd) { mutableStateOf(settings.lsd) }
    var active by rememberSaveable(settings.active) { mutableStateOf(settings.active.toString()) }
    var peers by rememberSaveable(settings.peers) { mutableStateOf(settings.peers.toString()) }
    var down by rememberSaveable(settings.downloadLimit) { mutableStateOf(settings.downloadLimit.toString()) }
    var up by rememberSaveable(settings.uploadLimit) { mutableStateOf(settings.uploadLimit.toString()) }
    val activeCount = active.toIntOrNull()?.takeIf { it in 1..2 }
    val peerCount = peers.toIntOrNull()?.takeIf { it in 1..1000 }
    val downloadLimit = down.toIntOrNull()?.takeIf { it >= 0 }
    val uploadLimit = up.toIntOrNull()?.takeIf { it >= 0 }

    Toggle("Distributed hash table (DHT)", dht) { dht = it }
    Toggle("Peer exchange (PEX)", pex) { pex = it }
    Toggle("Local service discovery (LSD)", lsd) { lsd = it }
    NumberField("Active torrent downloads (1–2)", active, activeCount == null) { active = it }
    NumberField("Peer connections (1–1000)", peers, peerCount == null) { peers = it }
    NumberField("Download B/s (0 for unlimited)", down, downloadLimit == null) { down = it }
    NumberField("Upload B/s (0 for unlimited)", up, uploadLimit == null) { up = it }
    SeedingFields(settings, "Save BitTorrent settings", activeCount != null && peerCount != null &&
        downloadLimit != null && uploadLimit != null) {
        onSave(it.copy(dht = dht, pex = pex, lsd = lsd, active = requireNotNull(activeCount),
            peers = requireNotNull(peerCount), downloadLimit = requireNotNull(downloadLimit),
            uploadLimit = requireNotNull(uploadLimit)))
    }
}

@Composable
internal fun SeedingFields(
    settings: TorrentSettings,
    label: String,
    enabled: Boolean = true,
    onSave: (TorrentSettings) -> Unit,
) {
    var seed by rememberSaveable(settings.seed) { mutableStateOf(settings.seed) }
    var ratio by rememberSaveable(settings.ratio) { mutableStateOf(settings.ratio?.toString().orEmpty()) }
    var seconds by rememberSaveable(settings.seedSeconds) { mutableStateOf(settings.seedSeconds?.toString().orEmpty()) }
    val ratioValue = ratio.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }
    val timeValue = seconds.toLongOrNull()?.takeIf { it > 0 }
    val invalidRatio = ratio.isNotBlank() && ratioValue == null
    val invalidTime = seconds.isNotBlank() && timeValue == null
    Toggle("Seed after download", seed) { seed = it }
    NumberField("Seed ratio limit (optional)", ratio, invalidRatio, KeyboardType.Decimal) { ratio = it }
    NumberField("Seed time limit in seconds (optional)", seconds, invalidTime) { seconds = it }
    TextAction(label, {
        onSave(settings.copy(seed = seed, ratio = ratioValue, seedSeconds = timeValue))
    }, enabled && !invalidRatio && !invalidTime)
}

@Composable
internal fun Toggle(label: String, checked: Boolean, onChanged: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = TouchTarget).toggleable(checked, role = Role.Checkbox,
            onValueChange = onChanged),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked, onCheckedChange = null)
        Text(label)
    }
}

@Composable
private fun NumberField(
    label: String, value: String, invalid: Boolean, keyboard: KeyboardType = KeyboardType.Number,
    onChanged: (String) -> Unit,
) {
    OutlinedTextField(
        value, onChanged, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard), isError = invalid,
    )
}
