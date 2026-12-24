package com.caspianrz.octet.data.preferences

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.map
import com.caspianrz.octet.model.TorrentSettings

enum class Appearance(val label: String) {
    SYSTEM("System"), LIGHT("Light"), DARK("Dark")
}

private val Context.settings by preferencesDataStore(name = "octet_preferences")

class OctetPreferences(context: Context) {
    private val store = context.applicationContext.settings
    private val appearanceKey = stringPreferencesKey("appearance")

    private val notificationPermissionRequestedKey = booleanPreferencesKey("notification_permission_requested")
    val notificationPermissionRequested = store.data.map { it[notificationPermissionRequestedKey] ?: false }

    suspend fun markNotificationPermissionRequested() {
        store.edit { it[notificationPermissionRequestedKey] = true }
    }

    private val destinationKey = stringPreferencesKey("destination_tree")
    val destinationTree = store.data.map { it[destinationKey] }

    suspend fun setDestination(treeUri: String?) {
        store.edit { if (treeUri == null) it.remove(destinationKey) else it[destinationKey] = treeUri }
    }

    private val wifiOnlyKey = booleanPreferencesKey("wifi_only")
    val wifiOnly = store.data.map { it[wifiOnlyKey] ?: false }

    suspend fun setWifiOnly(enabled: Boolean) {
        store.edit { it[wifiOnlyKey] = enabled }
    }

    val appearance = store.data.map { preferences ->
        Appearance.entries.firstOrNull { it.name == preferences[appearanceKey] }
            ?: Appearance.SYSTEM
    }

    val torrents = store.data.map { preferences ->
        TorrentSettings(
            dht = preferences[dht] ?: true,
            pex = preferences[pex] ?: true,
            lsd = preferences[lsd] ?: false,
            active = preferences[active] ?: 2,
            peers = preferences[peers] ?: 100,
            downloadLimit = preferences[downloadLimit] ?: 0,
            uploadLimit = preferences[uploadLimit] ?: 0,
            seed = preferences[seed] ?: true,
            ratio = preferences[ratio],
            seedSeconds = preferences[seedSeconds],
        )
    }

    suspend fun setTorrents(settings: TorrentSettings) {
        store.edit {
            it[dht] = settings.dht
            it[pex] = settings.pex
            it[lsd] = settings.lsd
            it[active] = settings.active
            it[peers] = settings.peers
            it[downloadLimit] = settings.downloadLimit
            it[uploadLimit] = settings.uploadLimit
            it[seed] = settings.seed
            if (settings.ratio == null) it.remove(ratio) else it[ratio] = settings.ratio
            if (settings.seedSeconds == null) it.remove(seedSeconds) else it[seedSeconds] = settings.seedSeconds
        }
    }

    private val dht = booleanPreferencesKey("torrent_dht")
    private val pex = booleanPreferencesKey("torrent_pex")
    private val lsd = booleanPreferencesKey("torrent_lsd")
    private val active = intPreferencesKey("torrent_active")
    private val peers = intPreferencesKey("torrent_peers")
    private val downloadLimit = intPreferencesKey("torrent_download_limit")
    private val uploadLimit = intPreferencesKey("torrent_upload_limit")
    private val seed = booleanPreferencesKey("torrent_seed")
    private val ratio = doublePreferencesKey("torrent_ratio")
    private val seedSeconds = longPreferencesKey("torrent_seed_seconds")

    suspend fun setAppearance(appearance: Appearance) {
        store.edit { it[appearanceKey] = appearance.name }
    }
}
