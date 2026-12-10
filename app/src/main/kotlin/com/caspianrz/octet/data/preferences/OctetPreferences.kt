package com.caspianrz.octet.data.preferences

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.map

enum class Appearance(val label: String) {
    SYSTEM("System"), LIGHT("Light"), DARK("Dark")
}

private val Context.settings by preferencesDataStore(name = "octet_preferences")

class OctetPreferences(context: Context) {
    private val store = context.applicationContext.settings
    private val appearanceKey = stringPreferencesKey("appearance")

    val appearance = store.data.map { preferences ->
        Appearance.entries.firstOrNull { it.name == preferences[appearanceKey] }
            ?: Appearance.SYSTEM
    }

    suspend fun setAppearance(appearance: Appearance) {
        store.edit { it[appearanceKey] = appearance.name }
    }
}
