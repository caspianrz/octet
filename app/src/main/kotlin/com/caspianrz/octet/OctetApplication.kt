package com.caspianrz.octet

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.room.Room
import com.caspianrz.octet.data.local.OctetDatabase
import com.caspianrz.octet.data.preferences.OctetPreferences
import com.caspianrz.octet.data.repository.DownloadRepository
import com.caspianrz.octet.engine.NativeDownloadEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import java.io.File

class OctetApplication : Application() {
    private val applicationScope = CoroutineScope(SupervisorJob())

    val repository by lazy {
        DownloadRepository(
            database = Room.databaseBuilder(this, OctetDatabase::class.java, "octet.db").build(),
            preferences = OctetPreferences(this),
            engine = NativeDownloadEngine(File(filesDir, "downloads"), contentResolver),
            applicationScope = applicationScope,
            wifiConnected = wifiConnected(),
        )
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
