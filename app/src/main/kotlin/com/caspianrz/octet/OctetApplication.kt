package com.caspianrz.octet

import android.app.Application
import com.caspianrz.octet.background.ForegroundTransfers
import android.database.SQLException
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.room.Room
import com.caspianrz.octet.data.local.OctetDatabase
import com.caspianrz.octet.data.preferences.OctetPreferences
import com.caspianrz.octet.data.repository.DownloadRepository
import com.caspianrz.octet.engine.NativeDownloadEngine
import com.caspianrz.octet.data.storage.DownloadExporter
import com.caspianrz.octet.notifications.DownloadNotifications
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.retryWhen
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import java.io.File

class OctetApplication : Application() {
    private val applicationScope = CoroutineScope(SupervisorJob())

    internal val foregroundTransfers by lazy { ForegroundTransfers(this) }

    val notifications by lazy { DownloadNotifications(this) }

    val repository by lazy {
        DownloadRepository(
            database = Room.databaseBuilder(this, OctetDatabase::class.java, "octet.db").build(),
            preferences = OctetPreferences(this),
            engine = NativeDownloadEngine(File(filesDir, "downloads"), contentResolver),
            applicationScope = applicationScope,
            exporter = DownloadExporter(this),
            stagingDirectory = File(filesDir, "downloads"),
            wifiConnected = wifiConnected(),
            executionAllowed = foregroundTransfers.executionAllowed,
        ).also { repository ->
            // Once the app opens its repository, keep observing transfer state
            // for the process lifetime, not just while an Activity is visible.
            applicationScope.launch {
                repository.downloads.retryWhen { cause, _ ->
                    if (cause is IOException || cause is SQLException) {
                        delay(1_000)
                        true
                    } else false
                }.collect { notifications.update(it) }
            }
        }
    }

    private fun wifiConnected() = callbackFlow {
        val manager = getSystemService(ConnectivityManager::class.java)
        fun current() = manager.getNetworkCapabilities(manager.activeNetwork)
            ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                trySend(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
            }
            override fun onLost(network: Network) {
                trySend(current())
            }
        }
        manager.registerDefaultNetworkCallback(callback)
        trySend(current())
        awaitClose { manager.unregisterNetworkCallback(callback) }
    }
}
