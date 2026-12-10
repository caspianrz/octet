package com.caspianrz.octet

import android.app.Application
import androidx.room.Room
import com.caspianrz.octet.data.local.OctetDatabase
import com.caspianrz.octet.data.preferences.OctetPreferences
import com.caspianrz.octet.data.repository.DownloadRepository
import com.caspianrz.octet.engine.NativeDownloadEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import java.io.File

class OctetApplication : Application() {
    private val applicationScope = CoroutineScope(SupervisorJob())

    val repository by lazy {
        DownloadRepository(
            database = Room.databaseBuilder(this, OctetDatabase::class.java, "octet.db").build(),
            preferences = OctetPreferences(this),
            engine = NativeDownloadEngine(File(filesDir, "downloads")),
            applicationScope = applicationScope,
        )
    }
}
