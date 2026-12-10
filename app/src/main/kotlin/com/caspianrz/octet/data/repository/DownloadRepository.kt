package com.caspianrz.octet.data.repository

import android.database.SQLException
import androidx.room.withTransaction
import com.caspianrz.octet.data.local.DownloadRow
import com.caspianrz.octet.data.local.OctetDatabase
import com.caspianrz.octet.data.preferences.Appearance
import com.caspianrz.octet.data.preferences.OctetPreferences
import com.caspianrz.octet.engine.DownloadEngine
import com.caspianrz.octet.engine.NativeEngine
import com.caspianrz.octet.engine.TransferUpdate
import com.caspianrz.octet.model.Download
import com.caspianrz.octet.model.DownloadSource
import com.caspianrz.octet.model.DownloadState
import com.caspianrz.octet.model.FilePriority
import com.caspianrz.octet.model.Protocol
import com.caspianrz.octet.model.TorrentSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

class DownloadRepository(
    private val database: OctetDatabase,
    private val preferences: OctetPreferences,
    private val engine: DownloadEngine,
    applicationScope: CoroutineScope,
    private val wifiConnected: Flow<Boolean> = flowOf(false),
) {
    private val dao = database.downloads()
    private val mutex = Mutex()
    private val live = mutableSetOf<String>()
    private var initialized = false
    val appearance = preferences.appearance
    val torrentSettings = preferences.torrents
    val wifiOnly = preferences.wifiOnly
    private val torrentUpdates = MutableStateFlow<Map<String, TransferUpdate>>(emptyMap())
    val torrentStatistics = torrentUpdates.asStateFlow()
    val downloads = flow {
        withContext(Dispatchers.IO) { mutex.withLock { initialize() } }
        emitAll(dao.observe().map { rows -> rows.map(DownloadRow::download) })
    }

    init {
        applicationScope.launch(Dispatchers.IO) {
            combine(wifiOnly, wifiConnected) { restrict, connected -> !restrict || connected }
                .distinctUntilChanged().collect { allowed ->
                    mutex.withLock { engine.setNetworkAllowed(allowed) }
                }
        }
        applicationScope.launch(Dispatchers.IO) {
            var changedOnly = true
            while (isActive) {
                try {
                    mutex.withLock {
                        if (live.isNotEmpty()) syncTransfers(changedOnly)
                    }
                    changedOnly = true
                } catch (_: SQLException) {
                    changedOnly = false
                } catch (_: IOException) {
                    changedOnly = false
                }
                delay(250)
            }
        }
    }

    suspend fun enqueue(source: DownloadSource) = modify {
        val download = engine.enqueue(source)
        dao.insert(DownloadRow(download))
        if (!download.isSimulated) {
            try {
                engine.start(download)
                live.add(download.id)
            } catch (error: IOException) {
                dao.update(DownloadRow(download.copy(state = DownloadState.FAILED, error = error.message)))
            }
        }
    }

    suspend fun pause(id: String) = update(id) { download ->
        if (download.state.canPause) engine.pause(download) else download
    }

    suspend fun resume(id: String) = update(id) { download ->
        if (download.state == DownloadState.PAUSED) engine.resume(download) else download
    }

    suspend fun cancel(id: String) = update(id) { download ->
        if (!download.state.isHistory) engine.cancel(download) else download
    }

    suspend fun retry(id: String) = modify {
        val download = dao.find(id)?.download ?: return@modify
        if (download.state != DownloadState.FAILED || download.isSimulated) return@modify
        val updated = engine.retry(download, id in live)
        if (updated != download) {
            live.add(id)
            dao.update(DownloadRow(updated))
        }
    }

    suspend fun remove(id: String, deleteFiles: Boolean = false) = modify {
        val download = dao.find(id)?.download ?: return@modify
        if (download.protocol == Protocol.BITTORRENT && !download.isSimulated) {
            engine.removeTorrent(id, deleteFiles, id in live)
        } else if (id in live) {
            engine.remove(id)
        }
        live.remove(id)
        torrentUpdates.update { it - id }
        dao.remove(id)
    }

    suspend fun torrentDetails(id: String, advanced: Boolean) = withContext(Dispatchers.IO) {
        mutex.withLock { if (id in live) engine.torrentDetails(id, advanced) else null }
    }

    suspend fun priorities(id: String, values: Map<Int, FilePriority>) = modify {
        if (id in live) engine.priorities(id, values)
    }

    suspend fun recheck(id: String) = modify {
        if (id in live) engine.recheck(id)
    }

    suspend fun reannounce(id: String) = modify {
        if (id in live) engine.reannounce(id)
    }

    suspend fun torrentOptions(id: String, sequential: Boolean, settings: TorrentSettings) = modify {
        if (id in live) engine.torrentOptions(id, sequential, settings)
    }

    suspend fun setTorrentSettings(settings: TorrentSettings) = modify {
        engine.configureTorrents(settings)
        preferences.setTorrents(settings)
    }

    suspend fun setWifiOnly(enabled: Boolean) = modify {
        engine.setNetworkAllowed(!enabled || wifiConnected.first())
        preferences.setWifiOnly(enabled)
    }

    suspend fun setAppearance(appearance: Appearance) = preferences.setAppearance(appearance)

    suspend fun engineVersion(): String = withContext(Dispatchers.IO) { NativeEngine.version() }

    private suspend fun initialize() {
        if (!initialized) {
            dao.interruptHttp()
            engine.setNetworkAllowed(!wifiOnly.first() || wifiConnected.first())
            engine.configureTorrents(torrentSettings.first())
            for (row in dao.recoverableTorrents()) {
                val download = row.download
                try {
                    engine.start(download)
                    live.add(download.id)
                    if (download.state == DownloadState.PAUSED) engine.pause(download)
                } catch (error: IOException) {
                    dao.update(DownloadRow(download.copy(state = DownloadState.FAILED, error = error.message)))
                }
            }
            initialized = true
        }
    }

    private suspend fun syncTransfers(changedOnly: Boolean) {
        val updates = engine.poll(changedOnly)
        if (updates.isEmpty()) return
        val finished = mutableListOf<String>()
        database.withTransaction {
            for (update in updates) {
                if (update.id !in live) continue
                val row = dao.find(update.id) ?: continue
                val download = update.applyTo(row.download)
                if (download != row.download) dao.update(DownloadRow(download))
                if (download.protocol == Protocol.BITTORRENT) {
                    torrentUpdates.update { it + (update.id to update) }
                } else if (download.state == DownloadState.COMPLETED || download.state == DownloadState.CANCELLED) {
                    finished.add(update.id)
                }
            }
        }
        for (id in finished) {
            engine.remove(id)
            live.remove(id)
        }
    }

    private suspend fun modify(action: suspend () -> Unit) = withContext(Dispatchers.IO + NonCancellable) {
        mutex.withLock {
            initialize()
            action()
        }
    }

    private suspend fun update(id: String, transform: (Download) -> Download) = modify {
        val row = dao.find(id) ?: return@modify
        val updated = transform(row.download)
        if (updated != row.download) dao.update(DownloadRow(updated))
    }
}
