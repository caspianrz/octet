package com.caspianrz.octet.engine

import com.caspianrz.octet.model.Download
import com.caspianrz.octet.model.DownloadSource
import com.caspianrz.octet.model.DownloadState
import com.caspianrz.octet.model.Protocol
import java.util.UUID

class FakeDownloadEngine : DownloadEngine {
    override fun enqueue(source: DownloadSource) = Download(
        id = "sample-${UUID.randomUUID()}",
        displayName = source.name,
        sourceUri = source.uri,
        protocol = source.protocol,
        state = DownloadState.QUEUED,
        createdAtMillis = System.currentTimeMillis(),
    )

    override fun pause(download: Download): Download =
        if (download.state.canPause) {
            download.copy(state = DownloadState.PAUSED, downloadSpeed = 0, uploadSpeed = 0)
        } else {
            download
        }

    override fun resume(download: Download): Download =
        if (download.state == DownloadState.PAUSED) {
            download.copy(state = DownloadState.QUEUED)
        } else {
            download
        }

    companion object {
        fun samples(now: Long) = listOf(
            Download(
                id = "sample-image",
                displayName = "debian-live.iso",
                sourceUri = "https://example.com/debian-live.iso",
                protocol = Protocol.HTTP,
                state = DownloadState.DOWNLOADING,
                totalBytes = 2_500_000_000L,
                downloadedBytes = 1_700_000_000L,
                downloadSpeed = 4_200_000,
                createdAtMillis = now - 60_000,
            ),
            Download(
                id = "sample-torrent",
                displayName = "Blender open movies",
                sourceUri = "magnet:?xt=urn:btih:0000000000000000000000000000000000000000",
                protocol = Protocol.BITTORRENT,
                state = DownloadState.DOWNLOADING,
                totalBytes = 8_100_000_000L,
                downloadedBytes = 1_863_000_000L,
                uploadedBytes = 64_000_000,
                downloadSpeed = 1_500_000,
                uploadSpeed = 320_000,
                createdAtMillis = now - 120_000,
            ),
            Download(
                id = "sample-history",
                displayName = "public-domain-audio.zip",
                sourceUri = "https://example.com/public-domain-audio.zip",
                protocol = Protocol.HTTP,
                state = DownloadState.COMPLETED,
                totalBytes = 160_000_000,
                downloadedBytes = 160_000_000,
                createdAtMillis = now - 180_000,
            ),
        )
    }
}
