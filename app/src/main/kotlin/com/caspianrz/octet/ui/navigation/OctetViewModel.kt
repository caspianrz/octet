package com.caspianrz.octet.ui.navigation

import android.database.SQLException
import com.caspianrz.octet.background.ForegroundTransfers
import com.caspianrz.octet.background.BackgroundStartException
import com.caspianrz.octet.model.Protocol
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.caspianrz.octet.data.preferences.Appearance
import com.caspianrz.octet.data.repository.DownloadRepository
import com.caspianrz.octet.model.Download
import com.caspianrz.octet.model.DownloadSource
import com.caspianrz.octet.engine.TransferUpdate
import com.caspianrz.octet.model.FilePriority
import com.caspianrz.octet.model.TorrentDetails
import com.caspianrz.octet.model.TorrentSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException

data class OctetState(
    val downloads: List<Download>? = null,
    val appearance: Appearance = Appearance.SYSTEM,
    val engineVersion: String? = null,
    val error: String? = null,
    val submitting: Boolean = false,
    val incoming: DownloadSource? = null,
    val wifiOnly: Boolean = false,
    val destinationTree: String? = null,
    val destinationSaving: Boolean = false,
    val notificationPermissionRequested: Boolean = false,
    val torrentSettings: TorrentSettings = TorrentSettings(),
    val torrentStatistics: Map<String, TransferUpdate> = emptyMap(),
)

class OctetViewModel internal constructor(
    private val repository: DownloadRepository,
    private val foregroundTransfers: ForegroundTransfers,
) : ViewModel() {
    private val mutableState = MutableStateFlow(OctetState())
    val state = mutableState.asStateFlow()

    init {
        viewModelScope.launch {
            repository.notificationPermissionRequested.catch {
                if (it !is IOException) throw it
                report("Could not load notification preferences.")
            }.collect { requested -> mutableState.update { it.copy(notificationPermissionRequested = requested) } }
        }
        viewModelScope.launch {
            repository.destinationTree.catch {
                if (it !is IOException) throw it
                report("Could not load download destination.")
            }.collect { tree -> mutableState.update { it.copy(destinationTree = tree) } }
        }
        viewModelScope.launch {
            repository.wifiOnly.catch {
                if (it !is IOException) throw it
                report("Could not load network preferences.")
            }.collect { wifiOnly -> mutableState.update { it.copy(wifiOnly = wifiOnly) } }
        }
        viewModelScope.launch {
            repository.torrentSettings.catch {
                if (it !is IOException) throw it
                report("Could not load BitTorrent settings.")
            }.collect { settings -> mutableState.update { it.copy(torrentSettings = settings) } }
        }
        viewModelScope.launch {
            repository.torrentStatistics.collect { statistics ->
                mutableState.update { it.copy(torrentStatistics = statistics) }
            }
        }
        viewModelScope.launch {
            repository.downloads.catch {
                if (it !is SQLException && it !is IOException) throw it
                report("Could not load downloads.")
            }.collect { downloads -> mutableState.update { it.copy(downloads = downloads) } }
        }
        viewModelScope.launch {
            repository.appearance.catch {
                if (it !is IOException) throw it
                report("Could not load appearance preferences.")
            }.collect { appearance -> mutableState.update { it.copy(appearance = appearance) } }
        }
        viewModelScope.launch {
            val version = try {
                repository.engineVersion()
            } catch (_: LinkageError) {
                "Unavailable"
            }
            mutableState.update { it.copy(engineVersion = version) }
        }
    }

    fun enqueue(source: DownloadSource, onAdded: () -> Unit) {
        if (state.value.submitting) return
        mutableState.update { it.copy(submitting = true) }
        perform("Could not queue the download.") {
            try {
                if (source.protocol == Protocol.FTP) repository.enqueuePreferred(source)
                else foregroundTransfers.protect { repository.enqueuePreferred(source) }
                onAdded()
            } finally {
                mutableState.update { it.copy(submitting = false) }
            }
        }
    }

    fun pause(id: String) = perform("Could not pause the download.") { repository.pause(id) }

    fun resume(id: String) = perform("Could not resume the download.") { protectReal(id) { repository.resume(id) } }

    fun cancel(id: String) = perform("Could not cancel the download.") { repository.cancel(id) }

    fun retry(id: String) = perform("Could not retry the download.") { protectReal(id) { repository.retry(id) } }

    fun remove(id: String, deleteFiles: Boolean, onRemoved: () -> Unit) = perform("Could not remove the download.") {
        repository.remove(id, deleteFiles)
        onRemoved()
    }

    fun present(source: DownloadSource) {
        mutableState.update { it.copy(incoming = source) }
    }

    fun clearIncoming() {
        mutableState.update { it.copy(incoming = null) }
    }

    suspend fun torrentDetails(id: String, advanced: Boolean): TorrentDetails? = try {
        repository.torrentDetails(id, advanced)
    } catch (_: IOException) {
        null
    }

    fun priorities(id: String, values: Map<Int, FilePriority>, onSaved: () -> Unit) =
        perform("Could not set file priorities.") {
            protectReal(id) { repository.priorities(id, values) }
            onSaved()
        }

    fun recheck(id: String) = perform("Could not recheck the torrent.") { protectReal(id) { repository.recheck(id) } }

    fun reannounce(id: String) = perform("Could not contact trackers.") { protectReal(id) { repository.reannounce(id) } }

    fun torrentOptions(id: String, sequential: Boolean, settings: TorrentSettings) =
        perform("Could not update torrent options.") { protectReal(id) { repository.torrentOptions(id, sequential, settings) } }

    fun markNotificationPermissionRequested() = perform("Could not save notification preference.") {
        repository.markNotificationPermissionRequested()
    }

    fun setDestination(treeUri: String?) {
        if (state.value.destinationSaving) return
        mutableState.update { it.copy(destinationSaving = true) }
        perform("Could not save download destination.") {
            try {
                repository.setDestination(treeUri)
                mutableState.update { it.copy(destinationTree = treeUri) }
            } finally {
                mutableState.update { it.copy(destinationSaving = false) }
            }
        }
    }

    fun changeDestination(id: String, treeUri: String?) =
        changeTaskDestination("Could not change this destination. The download may have reached its save stage.") {
            repository.changeDestination(id, treeUri)
        }

    fun retryExport(id: String) = perform("Could not retry saving the download.") { protectReal(id) { repository.retryExport(id) } }
    fun retryExportAt(id: String, treeUri: String?) =
        changeTaskDestination("Could not retry saving at the selected destination.") {
            protectReal(id) { repository.retryExportAt(id, treeUri) }
        }

    private fun changeTaskDestination(error: String, action: suspend () -> Unit) {
        if (state.value.destinationSaving) return
        mutableState.update { it.copy(destinationSaving = true) }
        perform(error) {
            try {
                action()
            } finally {
                mutableState.update { it.copy(destinationSaving = false) }
            }
        }
    }

    fun setWifiOnly(enabled: Boolean) = perform("Could not save network preferences.") {
        repository.setWifiOnly(enabled)
    }

    fun setTorrentSettings(settings: TorrentSettings) = perform("Could not save BitTorrent settings.") {
        repository.setTorrentSettings(settings)
    }

    fun setAppearance(appearance: Appearance) = perform("Could not save appearance preferences.") {
        repository.setAppearance(appearance)
    }

    fun dismissError() {
        mutableState.update { it.copy(error = null) }
    }

    private fun report(message: String) {
        mutableState.update { it.copy(error = message) }
    }

    private suspend fun protectReal(id: String, action: suspend () -> Unit) {
        if (state.value.downloads?.find { it.id == id }?.isSimulated == true) action()
        else foregroundTransfers.protect(action)
    }

    private fun perform(error: String, action: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                action()
            } catch (_: SQLException) {
                report(error)
            } catch (failure: BackgroundStartException) {
                report(failure.message ?: error)
            } catch (_: IOException) {
                report(error)
            }
        }
    }
}
