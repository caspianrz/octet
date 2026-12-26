package com.caspianrz.octet.data.local

import androidx.room.AutoMigration
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Update
import com.caspianrz.octet.model.Download
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "downloads", primaryKeys = ["id"])
data class DownloadRow(@Embedded val download: Download)

@Entity(tableName = "initialization")
data class Initialization(@PrimaryKey val name: String)

@Dao
interface DownloadDao {
    @Query("SELECT * FROM downloads ORDER BY createdAtMillis DESC, id ASC")
    fun observe(): Flow<List<DownloadRow>>

    @Query("SELECT * FROM downloads WHERE protocol IN ('HTTP', 'BITTORRENT') AND id NOT LIKE 'sample-%' AND ((state IN ('COMPLETED', 'SEEDING') AND exportStatus IS NULL) OR exportStatus IN ('PENDING', 'SAVING'))")
    suspend fun pendingExports(): List<DownloadRow>

    @Query("""SELECT * FROM downloads WHERE protocol IN ('HTTP', 'BITTORRENT') AND id NOT LIKE 'sample-%'
        AND (state NOT IN ('COMPLETED', 'FAILED', 'CANCELLED', 'PAUSED', 'AWAITING_FILE_SELECTION')
            OR exportStatus IN ('PENDING', 'SAVING')
            OR (state IN ('COMPLETED', 'SEEDING') AND exportStatus IS NULL))""")
    suspend fun activeWork(): List<DownloadRow>

    @Query("SELECT * FROM downloads WHERE id = :id")
    suspend fun find(id: String): DownloadRow?

    @Insert
    suspend fun insert(vararg rows: DownloadRow)

    @Update
    suspend fun update(row: DownloadRow)

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun remove(id: String)

    @Query("""
        UPDATE downloads SET state = 'FAILED', downloadSpeed = 0, totalBytes = NULL,
        downloadedBytes = 0, error = 'The previous session ended. Retry to download from the beginning.'
        WHERE protocol = 'HTTP' AND id NOT LIKE 'sample-%'
        AND state NOT IN ('COMPLETED', 'FAILED', 'CANCELLED')
    """)
    suspend fun interruptHttp()

    @Query("""
        SELECT * FROM downloads WHERE protocol = 'BITTORRENT' AND id LIKE 'bt-%'
        AND state NOT IN ('COMPLETED', 'FAILED', 'CANCELLED')
        ORDER BY createdAtMillis ASC, id ASC
    """)
    suspend fun recoverableTorrents(): List<DownloadRow>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun initialize(marker: Initialization): Long
}

@Database(
    entities = [DownloadRow::class, Initialization::class],
    version = 3,
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3)],
)
abstract class OctetDatabase : RoomDatabase() {
    abstract fun downloads(): DownloadDao
}
