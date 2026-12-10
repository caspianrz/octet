package com.caspianrz.octet

import android.app.Application
import androidx.room.Room
import com.caspianrz.octet.data.local.OctetDatabase
import com.caspianrz.octet.data.preferences.OctetPreferences
import com.caspianrz.octet.data.repository.DownloadRepository
import com.caspianrz.octet.engine.FakeDownloadEngine

class OctetApplication : Application() {
    val repository by lazy {
        DownloadRepository(
            database = Room.databaseBuilder(this, OctetDatabase::class.java, "octet.db").build(),
            preferences = OctetPreferences(this),
            engine = FakeDownloadEngine(),
        )
    }
}
