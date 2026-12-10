package com.caspianrz.octet.engine

import com.caspianrz.octet.model.Download
import com.caspianrz.octet.model.DownloadSource
import com.caspianrz.octet.model.DownloadState
import com.caspianrz.octet.model.FilePriority
import com.caspianrz.octet.model.TorrentDetails
import com.caspianrz.octet.model.TorrentSettings

interface DownloadEngine {
    fun enqueue(source: DownloadSource): Download
    fun start(download: Download) = Unit
    fun pause(download: Download): Download
    fun resume(download: Download): Download
    fun cancel(download: Download): Download =
        download.copy(state = DownloadState.CANCELLED, downloadSpeed = 0, uploadSpeed = 0)
    fun retry(download: Download, inSession: Boolean): Download = download
    fun remove(id: String) = Unit
    fun removeTorrent(id: String, deleteFiles: Boolean, inSession: Boolean) = remove(id)
    fun setNetworkAllowed(allowed: Boolean) = Unit
    fun configureTorrents(settings: TorrentSettings) = Unit
    fun torrentDetails(id: String, advanced: Boolean): TorrentDetails? = null
    fun priorities(id: String, values: Map<Int, FilePriority>) = Unit
    fun torrentOptions(id: String, sequential: Boolean, settings: TorrentSettings) = Unit
    fun recheck(id: String) = Unit
    fun reannounce(id: String) = Unit
    fun poll(changedOnly: Boolean): List<TransferUpdate> = emptyList()
}

data class TransferUpdate(
    val id: String,
    val state: DownloadState,
    val displayName: String,
    val totalBytes: Long?,
    val downloadedBytes: Long,
    val downloadSpeed: Long,
    val error: String?,
    val destination: String?,
    val uploadedBytes: Long = 0,
    val uploadSpeed: Long = 0,
    val peers: Int = 0,
    val seeds: Int = 0,
    val ratio: Double? = null,
) {
    fun applyTo(download: Download) = download.copy(
        state = state,
        displayName = displayName,
        totalBytes = totalBytes,
        downloadedBytes = downloadedBytes,
        downloadSpeed = downloadSpeed,
        error = error,
        destination = destination,
        uploadedBytes = uploadedBytes,
        uploadSpeed = uploadSpeed,
    )
}
