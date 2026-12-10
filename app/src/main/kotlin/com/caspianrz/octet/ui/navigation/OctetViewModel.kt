package com.caspianrz.octet.ui.navigation

import android.database.SQLException
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.caspianrz.octet.data.preferences.Appearance
import com.caspianrz.octet.data.repository.DownloadRepository
import com.caspianrz.octet.model.Download
import com.caspianrz.octet.model.DownloadSource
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
)

class OctetViewModel(private val repository: DownloadRepository) : ViewModel() {
    private val mutableState = MutableStateFlow(OctetState())
    val state = mutableState.asStateFlow()

    init {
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
                repository.enqueue(source)
                onAdded()
            } finally {
                mutableState.update { it.copy(submitting = false) }
            }
        }
    }

    fun pause(id: String) = perform("Could not pause the download.") { repository.pause(id) }

    fun resume(id: String) = perform("Could not resume the download.") { repository.resume(id) }

    fun cancel(id: String) = perform("Could not cancel the download.") { repository.cancel(id) }

    fun retry(id: String) = perform("Could not retry the download.") { repository.retry(id) }

    fun remove(id: String, onRemoved: () -> Unit) = perform("Could not remove the download.") {
        repository.remove(id)
        onRemoved()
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

    private fun perform(error: String, action: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                action()
            } catch (_: SQLException) {
                report(error)
            } catch (_: IOException) {
                report(error)
            }
        }
    }
}
