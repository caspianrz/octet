package com.caspianrz.octet.data.repository

import android.database.SQLException
import androidx.room.withTransaction
import com.caspianrz.octet.data.local.DownloadRow
import com.caspianrz.octet.data.local.OctetDatabase
import com.caspianrz.octet.data.preferences.Appearance
import com.caspianrz.octet.data.preferences.OctetPreferences
import com.caspianrz.octet.engine.DownloadEngine
import com.caspianrz.octet.engine.NativeEngine
import com.caspianrz.octet.model.Download
import com.caspianrz.octet.model.DownloadSource
import com.caspianrz.octet.model.DownloadState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emitAll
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
) {
    private val dao = database.downloads()
    private val mutex = Mutex()
    private val live = mutableSetOf<String>()
    private var initialized = false
    val appearance = preferences.appearance
    val downloads = flow {
        withContext(Dispatchers.IO) { mutex.withLock { initialize() } }
        emitAll(dao.observe().map { rows -> rows.map(DownloadRow::download) })
    }

    init {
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

    suspend fun remove(id: String) = modify {
        dao.remove(id)
        if (live.remove(id)) engine.remove(id)
    }

    suspend fun setAppearance(appearance: Appearance) = preferences.setAppearance(appearance)

    suspend fun engineVersion(): String = withContext(Dispatchers.IO) { NativeEngine.version() }

    private suspend fun initialize() {
        if (!initialized) {
            dao.interruptHttp()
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
                if (download.state == DownloadState.COMPLETED || download.state == DownloadState.CANCELLED) {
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
