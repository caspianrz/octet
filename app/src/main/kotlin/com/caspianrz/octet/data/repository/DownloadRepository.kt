package com.caspianrz.octet.data.repository

import android.database.SQLException
import com.caspianrz.octet.background.TransferWork
import com.caspianrz.octet.background.PendingNativeWork
import com.caspianrz.octet.data.storage.ExportSuspendedException
import androidx.room.withTransaction
import com.caspianrz.octet.data.local.DownloadRow
import com.caspianrz.octet.data.local.OctetDatabase
import com.caspianrz.octet.data.preferences.Appearance
import com.caspianrz.octet.data.preferences.OctetPreferences
import com.caspianrz.octet.data.storage.DownloadExporter
import com.caspianrz.octet.data.storage.validateExportPaths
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
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.retryWhen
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
import java.io.File
import org.json.JSONArray

class DownloadRepository(
    private val database: OctetDatabase,
    private val preferences: OctetPreferences,
    private val engine: DownloadEngine,
    private val applicationScope: CoroutineScope,
    private val exporter: DownloadExporter,
    private val stagingDirectory: File,
    private val wifiConnected: Flow<Boolean> = flowOf(false),
    private val executionAllowed: StateFlow<Boolean> = MutableStateFlow(true),
) {
    private val dao = database.downloads()
    private val mutex = Mutex()
    private val live = mutableSetOf<String>()
    private var initialized = false
    private val exporting = mutableSetOf<String>()
    private val work = MutableStateFlow<TransferWork?>(null)
    private val pendingNative = PendingNativeWork()
    internal val foregroundWork = work.asStateFlow()
    val destinationTree = preferences.destinationTree
    val notificationPermissionRequested = preferences.notificationPermissionRequested

    suspend fun markNotificationPermissionRequested() = preferences.markNotificationPermissionRequested()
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
            combine(wifiOnly, wifiConnected, executionAllowed) { restrict, connected, permitted ->
                permitted && (!restrict || connected)
            }
                .distinctUntilChanged()
                .map { allowed ->
                    mutex.withLock { engine.setNetworkAllowed(allowed && executionAllowed.value) }
                }
                .retryWhen { cause, _ ->
                    if (cause is IOException) { delay(250); true } else false
                }.collect { }
        }
        applicationScope.launch(Dispatchers.IO) {
            var changedOnly = true
            while (isActive) {
                try {
                    mutex.withLock {
                        if (live.isNotEmpty()) syncTransfers(changedOnly)
                        if (initialized) {
                            scheduleExports()
                            publishWork()
                        }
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

    suspend fun enqueuePreferred(source: DownloadSource) = modify {
        enqueueLocked(source, destinationTree.first())
    }

    suspend fun enqueue(source: DownloadSource, treeUri: String?) = modify {
        enqueueLocked(source, treeUri)
    }

    private suspend fun enqueueLocked(source: DownloadSource, treeUri: String?) {
        // Snapshot the preferred (or explicitly selected) folder when the
        // transfer starts. Later changes to Settings cannot reroute the task.
        val download = engine.enqueue(source).copy(exportTreeUri = treeUri)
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
        if (download.state == DownloadState.PAUSED) {
            engine.resume(download).also { pendingNative.reserve(download) }
        } else download
    }

    suspend fun cancel(id: String) = update(id) { download ->
        if (!download.state.isHistory) engine.cancel(download) else download
    }

    suspend fun retry(id: String) = modify {
        val download = dao.find(id)?.download ?: return@modify
        if (download.state != DownloadState.FAILED || download.isSimulated) return@modify
        val updated = engine.retry(download, id in live)
        pendingNative.reserve(download)
        if (updated != download) {
            live.add(id)
            dao.update(DownloadRow(updated))
        }
    }

    suspend fun remove(id: String, deleteFiles: Boolean = false) = modify {
        val download = dao.find(id)?.download ?: return@modify
        if (id in exporting) throw IOException("Wait until Octet finishes saving the file.")
        if (download.protocol == Protocol.BITTORRENT && !download.isSimulated) {
            engine.removeTorrent(id, deleteFiles, id in live)
        } else if (id in live) {
            engine.remove(id)
        }
        live.remove(id)
        pendingNative.remove(id)
        torrentUpdates.update { it - id }
        dao.remove(id)
    }

    suspend fun torrentDetails(id: String, advanced: Boolean) = withContext(Dispatchers.IO) {
        mutex.withLock { if (id in live) engine.torrentDetails(id, advanced) else null }
    }

    suspend fun priorities(id: String, values: Map<Int, FilePriority>) = modify {
        if (id in exporting) throw IOException("Wait until Octet finishes saving the selected files.")
        if (id in live) {
            engine.priorities(id, values)
            dao.find(id)?.download?.let(pendingNative::reserve)
        }
    }

    suspend fun recheck(id: String) = modify {
        if (id in exporting) throw IOException("Wait until Octet finishes saving the selected files.")
        if (id in live) {
            engine.recheck(id)
            dao.find(id)?.download?.let(pendingNative::reserve)
        }
    }

    suspend fun reannounce(id: String) = modify {
        if (id in live) {
            engine.reannounce(id)
            dao.find(id)?.download?.let(pendingNative::reserve)
        }
    }

    suspend fun torrentOptions(id: String, sequential: Boolean, settings: TorrentSettings) = modify {
        if (id in live) {
            engine.torrentOptions(id, sequential, settings)
            dao.find(id)?.download?.let(pendingNative::reserve)
        }
    }

    suspend fun setTorrentSettings(settings: TorrentSettings) = modify {
        engine.configureTorrents(settings)
        preferences.setTorrents(settings)
    }

    suspend fun setWifiOnly(enabled: Boolean) = modify {
        engine.setNetworkAllowed(executionAllowed.value && (!enabled || wifiConnected.first()))
        preferences.setWifiOnly(enabled)
    }

    suspend fun setDestination(treeUri: String?) = preferences.setDestination(treeUri)

    suspend fun changeDestination(id: String, treeUri: String?) = modify {
        val download = dao.find(id)?.download ?: throw IOException("Download no longer exists.")
        // Serialize with native completion polling and scheduling under the same
        // mutex. Never redirect a published, failed, or in-flight export.
        if (download.state.isHistory || download.state == DownloadState.SEEDING ||
            download.state == DownloadState.FINALIZING || download.exportStatus != null || id in exporting) {
            throw IOException("The download has already reached its save stage.")
        }
        if (download.exportTreeUri != treeUri) {
            dao.update(DownloadRow(download.copy(exportTreeUri = treeUri)))
        }
    }

    suspend fun retryExport(id: String) = modify {
        retryExportLocked(id, replaceDestination = false, treeUri = null)
    }

    suspend fun retryExportAt(id: String, treeUri: String?) = modify {
        retryExportLocked(id, replaceDestination = true, treeUri = treeUri)
    }

    private suspend fun retryExportLocked(id: String, replaceDestination: Boolean, treeUri: String?) {
        val download = dao.find(id)?.download ?: return
        if (download.exportStatus != "FAILED" || id in exporting) {
            if (replaceDestination) throw IOException("The save is no longer available to retry.")
            return
        }
        val selected = if (replaceDestination) download.copy(exportTreeUri = treeUri) else download
        val updated = if (selected.exportManifest == null) prepareExport(selected)
            else selected.copy(exportStatus = "PENDING", exportError = null)
        dao.update(DownloadRow(updated))
        scheduleExports()
    }

    suspend fun setAppearance(appearance: Appearance) = preferences.setAppearance(appearance)

    suspend fun engineVersion(): String = withContext(Dispatchers.IO) { NativeEngine.version() }

    private suspend fun initialize() {
        if (!initialized) {
            dao.interruptHttp()
            engine.setNetworkAllowed(executionAllowed.value && (!wifiOnly.first() || wifiConnected.first()))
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
            scheduleExports()
            publishWork()
        }
    }

    private suspend fun publishWork() {
        try {
            work.value = TransferWork.from(dao.activeWork().map(DownloadRow::download))
                .copy(starting = pendingNative.count())
        } catch (error: SQLException) {
            // Do not publish a false idle snapshot after a failed observation.
            if (work.value?.active != true) work.value = null
            throw error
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
                pendingNative.observe(update.id, update.state)
                var download = update.applyTo(row.download)
                if (readyToExport(download) && download.exportStatus == null)
                    download = prepareExport(download)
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
            pendingNative.remove(id)
        }
    }

    private fun readyToExport(download: Download) = !download.isSimulated &&
        (download.state == DownloadState.COMPLETED || download.state == DownloadState.SEEDING)

    // Capture the exact native selection while torrent metadata is available.
    // Saved manifest is retained across process restarts and export retries.
    private fun prepareExport(download: Download): Download {
        if (!readyToExport(download)) return download
        return try {
            val root = stagingRoot(download)
            val paths = if (download.protocol == Protocol.BITTORRENT) {
                val details = engine.torrentDetails(download.id, false)
                    ?: throw IOException("Torrent file metadata is unavailable. The received files are still in Octet.")
                val selected = details.files.filter { it.priority != FilePriority.SKIP }
                val paths = selected.map { it.path }
                val validated = validateExportPaths(root, paths)
                if (validated.zip(selected).any { (file, metadata) -> file.length != metadata.size })
                    throw IOException("A selected torrent file is missing or incomplete. The received files are still in Octet.")
                paths
            } else {
                val paths = listOf(File(requireNotNull(download.destination)).name)
                validateExportPaths(root, paths)
                paths
            }
            if (paths.isEmpty()) throw IOException("No selected files to save.")
            download.copy(exportStatus = "PENDING", exportError = null,
                exportManifest = JSONArray(paths).toString())
        } catch (error: IOException) {
            download.copy(exportStatus = "FAILED", exportError = error.message ?: "Could not locate received files.")
        } catch (_: IllegalArgumentException) {
            download.copy(exportStatus = "FAILED", exportError = "The received file path is unavailable.")
        }
    }

    private fun stagingRoot(download: Download): File {
        val destination = download.destination?.let(::File)
            ?: throw IOException("The received file path is unavailable.")
        val root = if (download.protocol == Protocol.BITTORRENT) destination
            else destination.parentFile ?: throw IOException("The received file path is unavailable.")
        val base = stagingDirectory.canonicalFile
        val canonical = root.canonicalFile
        if (!canonical.path.startsWith(base.path + File.separator))
            throw IOException("The received file path is outside Octet storage.")
        return canonical
    }

    private suspend fun scheduleExports() {
        if (!executionAllowed.value) return
        for (row in dao.pendingExports()) {
            if (!executionAllowed.value) return
            var download = row.download
            if (download.isSimulated || download.id in exporting) continue
            if (download.exportManifest == null) {
                // A migrated completed HTTP download can be exported from its
                // retained staging file. Never guess a legacy torrent's selection.
                if (download.protocol == Protocol.BITTORRENT && download.id in live)
                    continue // Wait for a fresh native verified-completion update.
                download = prepareExport(download)
                dao.update(DownloadRow(download))
            }
            if (download.exportStatus !in setOf("PENDING", "SAVING") || download.exportManifest == null) continue
            val snapshot = download.copy(exportStatus = "SAVING", exportError = null)
            dao.update(DownloadRow(snapshot))
            exporting.add(snapshot.id)
            applicationScope.launch(Dispatchers.IO) {
                val result = try {
                    val manifest = JSONArray(snapshot.exportManifest)
                    val paths = List(manifest.length()) { manifest.getString(it) }
                    val exported = exporter.export(snapshot.id, stagingRoot(snapshot), paths, snapshot.exportTreeUri) {
                        executionAllowed.value
                    }
                    snapshot.copy(exportStatus = "SAVED", exportLocation = exported.location,
                        exportUris = JSONArray(exported.uris).toString(), exportError = null)
                } catch (_: ExportSuspendedException) {
                    snapshot.copy(exportStatus = "PENDING", exportError = null)
                } catch (error: Exception) {
                    if (error is kotlinx.coroutines.CancellationException) throw error
                    snapshot.copy(exportStatus = "FAILED", exportError = error.message
                        ?: "Could not save the received files. Choose a destination and retry.")
                }
                withContext(NonCancellable) {
                    mutex.withLock {
                        try {
                            dao.find(snapshot.id)?.download?.let { current ->
                                dao.update(DownloadRow(current.copy(
                                    exportStatus = result.exportStatus, exportError = result.exportError,
                                    exportLocation = result.exportLocation, exportUris = result.exportUris,
                                )))
                            }
                        } catch (_: SQLException) {
                            // The durable export journal lets a subsequent sync recover this result.
                        } finally {
                            exporting.remove(snapshot.id)
                            runCatching { publishWork() }
                        }
                    }
                }
            }
        }
    }

    private suspend fun modify(action: suspend () -> Unit) = withContext(Dispatchers.IO + NonCancellable) {
        mutex.withLock {
            initialize()
            try { action() } finally {
                // A failed observation must not turn a successfully submitted
                // native command into a reported failure. Polling retries it.
                try { publishWork() } catch (_: SQLException) { }
            }
        }
    }

    private suspend fun update(id: String, transform: (Download) -> Download) = modify {
        val row = dao.find(id) ?: return@modify
        val updated = transform(row.download)
        if (updated != row.download) dao.update(DownloadRow(updated))
    }
}
