package com.caspianrz.octet.ui.settings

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
import com.caspianrz.octet.ui.components.PageHeader
import com.caspianrz.octet.ui.components.SecondaryText
import com.caspianrz.octet.ui.components.SectionDivider
import com.caspianrz.octet.ui.theme.TouchTarget

@Composable
fun SettingsScreen(
    appearance: Appearance,
    engineVersion: String?,
    onBack: () -> Unit,
    onAppearance: (Appearance) -> Unit,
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
        SettingSection("Downloads", "Destination and queue controls are planned.")
        SettingSection("BitTorrent", "Session and seeding controls are planned.")
        SettingSection("Bandwidth", "Download and upload limits are planned.")
        SettingSection("Network", "Connection preferences are planned.")
        SettingSection("Notifications", "Transfer notifications are planned.")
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
