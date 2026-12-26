package com.caspianrz.octet.model

enum class Protocol(val label: String) {
    HTTP("HTTP"), FTP("FTP"), BITTORRENT("BitTorrent")
}

enum class DownloadState(val label: String) {
    QUEUED("Queued"), RESOLVING("Resolving"), DOWNLOADING("Downloading"),
    FETCHING_METADATA("Fetching metadata"), AWAITING_FILE_SELECTION("Choose files"),
    WAITING_FOR_NETWORK("Waiting for network"), PAUSED("Paused"), RETRYING("Retrying"), FINALIZING("Finalizing"), CHECKING("Checking"), SEEDING("Seeding"),
    COMPLETED("Completed"), FAILED("Failed"), CANCELLED("Cancelled");

    val isHistory: Boolean
        get() = this == COMPLETED || this == FAILED || this == CANCELLED

    val canPause: Boolean
        get() = !isHistory && this != PAUSED && this != FINALIZING
}

data class Download(
    val id: String,
    val displayName: String,
    val sourceUri: String,
    val protocol: Protocol,
    val state: DownloadState,
    val totalBytes: Long? = null,
    val downloadedBytes: Long = 0,
    val uploadedBytes: Long = 0,
    val downloadSpeed: Long = 0,
    val uploadSpeed: Long = 0,
    val createdAtMillis: Long,
    val error: String? = null,
    val destination: String? = null, // Private native staging path; never expose as public location.
    val exportStatus: String? = null,
    val exportError: String? = null,
    val exportLocation: String? = null,
    val exportUris: String? = null,
    val exportManifest: String? = null,
    val exportTreeUri: String? = null,
) {
    val isSimulated: Boolean
        get() = id.startsWith("sample-") || protocol == Protocol.FTP ||
            (protocol == Protocol.BITTORRENT && !id.startsWith("bt-"))

    val progress: Float?
        get() = when {
            state == DownloadState.COMPLETED || state == DownloadState.SEEDING -> 1f
            totalBytes == null || totalBytes <= 0 -> null
            else -> (downloadedBytes.toDouble() / totalBytes).toFloat().coerceIn(0f, 1f)
        }

    val remainingSeconds: Long?
        get() = if (state == DownloadState.DOWNLOADING && totalBytes != null &&
            totalBytes > downloadedBytes && downloadSpeed > 0
        ) {
            val remaining = totalBytes - downloadedBytes
            (remaining - 1) / downloadSpeed + 1
        } else {
            null
        }
}
