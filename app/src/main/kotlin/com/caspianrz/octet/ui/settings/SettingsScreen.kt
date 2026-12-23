package com.caspianrz.octet.ui.settings

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.caspianrz.octet.data.preferences.Appearance
import com.caspianrz.octet.model.TorrentSettings
import com.caspianrz.octet.ui.components.PageHeader
import com.caspianrz.octet.ui.components.SecondaryText
import com.caspianrz.octet.ui.components.SectionDivider
import com.caspianrz.octet.ui.components.TextAction
import com.caspianrz.octet.ui.theme.TouchTarget

@Composable
fun SettingsScreen(
    appearance: Appearance,
    engineVersion: String?,
    onBack: () -> Unit,
    onAppearance: (Appearance) -> Unit,
    torrentSettings: TorrentSettings,
    onTorrentSettings: (TorrentSettings) -> Unit,
    wifiOnly: Boolean,
    onWifiOnly: (Boolean) -> Unit,
    destinationLabel: String,
    destinationSaving: Boolean,
    canResetDestination: Boolean,
    onChooseDestination: () -> Unit,
    onResetDestination: () -> Unit,
    needsDestination: Boolean,
    notificationsEnabled: Boolean,
    onManageNotifications: () -> Unit,
) {
    Column(
        Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        PageHeader("Settings", onBack)
        Text("Appearance", style = MaterialTheme.typography.titleMedium)
        Column(Modifier.selectableGroup()) {
            Appearance.entries.forEach { option ->
                val selected = option == appearance
                Row(
                    Modifier.fillMaxWidth().heightIn(min = TouchTarget)
                        .selectable(selected, role = Role.RadioButton) { onAppearance(option) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = selected, onClick = null)
                    Text(option.label, Modifier.padding(start = 12.dp))
                }
            }
        }
        SectionDivider()
        Text("Downloads", style = MaterialTheme.typography.titleMedium)
        SecondaryText("Save completed files to")
        Text(destinationLabel)
        if (needsDestination) SecondaryText("Choose a folder to save completed downloads on this Android version.")
        SecondaryText("This applies to new downloads and retried saves. Octet keeps private working files for active transfers.")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            SecondaryText("Android does not allow choosing the root Downloads folder. Select a subfolder or use the default destination.")
        }
        if (destinationSaving) SecondaryText("Updating destination…")
        TextAction("Choose folder", onChooseDestination, !destinationSaving)
        if (canResetDestination) TextAction("Use default Downloads folder", onResetDestination, !destinationSaving)
        SectionDivider()
        Text("BitTorrent", style = MaterialTheme.typography.titleMedium)
        TorrentSettingsFields(torrentSettings, onTorrentSettings)
        SectionDivider()
        Text("Network", style = MaterialTheme.typography.titleMedium)
        Toggle("Download and seed over Wi-Fi only", wifiOnly, onWifiOnly)
        SectionDivider()
        Text("Notifications", style = MaterialTheme.typography.titleMedium)
        SecondaryText(if (notificationsEnabled) "Transfer progress and results" else "Transfer notifications are off")
        TextAction(if (notificationsEnabled) "Manage notifications" else "Enable notifications", onManageNotifications)
        SettingSection("About", "Native engine · ${engineVersion ?: "Loading…"}")
    }
}

@Composable
private fun SettingSection(title: String, description: String) {
    SectionDivider()
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        SecondaryText(description)
    }
}
