package com.caspianrz.octet.model

data class TorrentSettings(
    val dht: Boolean = true,
    val pex: Boolean = true,
    val lsd: Boolean = false,
    val active: Int = 2,
    val peers: Int = 100,
    val downloadLimit: Int = 0,
    val uploadLimit: Int = 0,
    val seed: Boolean = true,
    val ratio: Double? = null,
    val seedSeconds: Long? = null,
)

enum class FilePriority(val label: String) {
    SKIP("Skip"), LOW("Low"), NORMAL("Normal"), HIGH("High")
}

data class TorrentFile(
    val index: Int,
    val path: String,
    val size: Long,
    val downloaded: Long,
    val priority: FilePriority,
)

data class TorrentPeer(
    val address: String,
    val client: String,
    val downloadRate: Long,
    val uploadRate: Long,
    val progress: Float,
    val encrypted: Boolean,
)

data class TorrentDetails(
    val v1: String,
    val v2: String,
    val size: Long,
    val pieceSize: Int,
    val pieces: Int,
    val privateTorrent: Boolean,
    val sequential: Boolean,
    val files: List<TorrentFile>,
    val trackers: List<String>,
    val peers: List<TorrentPeer>,
)
