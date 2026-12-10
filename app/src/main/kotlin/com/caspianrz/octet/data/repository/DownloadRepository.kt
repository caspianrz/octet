package com.caspianrz.octet.data.repository

import androidx.room.withTransaction
import com.caspianrz.octet.data.local.DownloadRow
import com.caspianrz.octet.data.local.Initialization
import com.caspianrz.octet.data.local.OctetDatabase
import com.caspianrz.octet.data.preferences.Appearance
import com.caspianrz.octet.data.preferences.OctetPreferences
import com.caspianrz.octet.engine.DownloadEngine
import com.caspianrz.octet.engine.FakeDownloadEngine
import com.caspianrz.octet.engine.NativeEngine
import com.caspianrz.octet.model.Download
import com.caspianrz.octet.model.DownloadSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

class DownloadRepository(
    private val database: OctetDatabase,
    private val preferences: OctetPreferences,
    private val engine: DownloadEngine,
    private val samples: () -> List<Download> = {
        FakeDownloadEngine.samples(System.currentTimeMillis())
    },
) {
    private val dao = database.downloads()
    val appearance = preferences.appearance
    val downloads = flow {
        database.withTransaction {
            if (dao.initialize(Initialization("sample_downloads")) != -1L) {
                dao.insert(*samples().map(::DownloadRow).toTypedArray())
            }
        }
        emitAll(dao.observe().map { rows -> rows.map(DownloadRow::download) })
    }

    suspend fun enqueue(source: DownloadSource) = dao.insert(DownloadRow(engine.enqueue(source)))

    suspend fun pause(id: String) = update(id, engine::pause)

    suspend fun resume(id: String) = update(id, engine::resume)

    suspend fun remove(id: String) = dao.remove(id)

    suspend fun setAppearance(appearance: Appearance) = preferences.setAppearance(appearance)

    suspend fun engineVersion(): String = withContext(Dispatchers.IO) { NativeEngine.version() }

    private suspend fun update(id: String, transform: (Download) -> Download) {
        database.withTransaction {
            val row = dao.find(id) ?: return@withTransaction
            dao.update(DownloadRow(transform(row.download)))
        }
    }
}
