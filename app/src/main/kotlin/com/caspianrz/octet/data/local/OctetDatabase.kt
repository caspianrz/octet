package com.caspianrz.octet.data.local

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

    @Query("SELECT * FROM downloads WHERE id = :id")
    suspend fun find(id: String): DownloadRow?

    @Insert
    suspend fun insert(vararg rows: DownloadRow)

    @Update
    suspend fun update(row: DownloadRow)

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun remove(id: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun initialize(marker: Initialization): Long
}

@Database(entities = [DownloadRow::class, Initialization::class], version = 1)
abstract class OctetDatabase : RoomDatabase() {
    abstract fun downloads(): DownloadDao
}
