package com.caspianrz.octet

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.caspianrz.octet.data.local.OctetDatabase
import com.caspianrz.octet.data.preferences.OctetPreferences
import com.caspianrz.octet.data.repository.DownloadRepository
import com.caspianrz.octet.data.storage.DownloadExporter
import com.caspianrz.octet.engine.FakeDownloadEngine
import com.caspianrz.octet.model.DownloadSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import com.caspianrz.octet.model.DownloadState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExportMigrationTest {
    @Test
    fun migrationPreservesCompletedHistory() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "export-migration-test.db"
        context.deleteDatabase(name)
        try {
            context.openOrCreateDatabase(name, 0, null).use { old ->
                old.execSQL("""CREATE TABLE downloads (
                    id TEXT NOT NULL PRIMARY KEY, displayName TEXT NOT NULL, sourceUri TEXT NOT NULL,
                    protocol TEXT NOT NULL, state TEXT NOT NULL, totalBytes INTEGER,
                    downloadedBytes INTEGER NOT NULL, uploadedBytes INTEGER NOT NULL,
                    downloadSpeed INTEGER NOT NULL, uploadSpeed INTEGER NOT NULL,
                    createdAtMillis INTEGER NOT NULL, error TEXT, destination TEXT)""")
                old.execSQL("CREATE TABLE initialization (name TEXT NOT NULL PRIMARY KEY)")
                old.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
                old.execSQL("INSERT INTO room_master_table VALUES (42, '4fe9fe4cb60814e5279d6908169a5789')")
                old.execSQL("""INSERT INTO downloads VALUES ('previous','archive.zip','https://example.com/archive.zip',
                    'HTTP','COMPLETED',123,123,0,0,0,1,NULL,'/private/transfer/archive.zip')""")
                old.version = 2
            }
            val database = Room.databaseBuilder(context, OctetDatabase::class.java, name).build()
            try {
                val row = runBlocking { requireNotNull(database.downloads().find("previous")).download }
                assertEquals(DownloadState.COMPLETED, row.state)
                assertEquals("/private/transfer/archive.zip", row.destination)
                assertEquals(123L, row.downloadedBytes)
                assertNull(row.exportStatus)
                assertNull(row.exportManifest)
                assertNull(row.exportTreeUri)
            } finally {
                database.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
    }
    @Test
    fun chosenDestinationIsStoredPerDownloadNotReadFromChangingPreference() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, OctetDatabase::class.java).build()
        val preferences = OctetPreferences(context)
        val oldPreference = preferences.destinationTree.first()
        val scope = CoroutineScope(SupervisorJob())
        try {
            // Simulated engine isolates the destination snapshot from any real
            // provider access, native transfers or notification permission.
            val preferred = "content://example/tree/default"
            val chosen = "content://example/tree/other"
            preferences.setDestination(preferred)
            val repository = DownloadRepository(
                database, preferences, FakeDownloadEngine(), scope,
                exporter = DownloadExporter(context), stagingDirectory = context.cacheDir,
            )
            repository.enqueue(requireNotNull(DownloadSource.fromLink("https://example.com/custom.zip")), chosen)
            preferences.setDestination("content://example/tree/new-default")
            repository.enqueue(requireNotNull(DownloadSource.fromLink("https://example.com/public.zip")), null)
            val downloads = repository.downloads.first()
            assertEquals(chosen, downloads.single { it.displayName == "custom.zip" }.exportTreeUri)
            assertNull(downloads.single { it.displayName == "public.zip" }.exportTreeUri)
        } finally {
            scope.coroutineContext[Job]?.cancelAndJoin()
            database.close()
            preferences.setDestination(oldPreference)
        }
    }

}
