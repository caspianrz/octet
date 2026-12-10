package com.caspianrz.octet.engine

import com.caspianrz.octet.model.Download
import com.caspianrz.octet.model.DownloadSource
import com.caspianrz.octet.model.DownloadState

interface DownloadEngine {
    fun enqueue(source: DownloadSource): Download
    fun start(download: Download) = Unit
    fun pause(download: Download): Download
    fun resume(download: Download): Download
    fun cancel(download: Download): Download =
        download.copy(state = DownloadState.CANCELLED, downloadSpeed = 0, uploadSpeed = 0)
    fun retry(download: Download, inSession: Boolean): Download = download
    fun remove(id: String) = Unit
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
) {
    fun applyTo(download: Download) = download.copy(
        state = state,
        displayName = displayName,
        totalBytes = totalBytes,
        downloadedBytes = downloadedBytes,
        downloadSpeed = downloadSpeed,
        error = error,
        destination = destination,
    )
}
