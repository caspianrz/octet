package com.caspianrz.octet

import com.caspianrz.octet.engine.FakeDownloadEngine
import com.caspianrz.octet.engine.TransferUpdate
import com.caspianrz.octet.model.DownloadSource
import com.caspianrz.octet.model.DownloadState
import com.caspianrz.octet.model.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadTest {
    @Test
    fun parsesSupportedLinks() {
        val http = requireNotNull(DownloadSource.fromLink(" https://example.com/a%20file.zip "))
        assertEquals(Protocol.HTTP, http.protocol)
        assertEquals("a file.zip", http.name)
        assertEquals(Protocol.FTP, DownloadSource.fromLink("ftp://example.com/file")?.protocol)
        assertEquals(Protocol.BITTORRENT, DownloadSource.fromLink("magnet:?xt=urn:btih:example")?.protocol)
    }

    @Test
    fun rejectsMissingHostAndUnsupportedSchemes() {
        assertNull(DownloadSource.fromLink("https:///file.zip"))
        assertNull(DownloadSource.fromLink("file:///file.zip"))
        assertNull(DownloadSource.fromLink("magnet:?dn=file"))
        assertNull(DownloadSource.fromLink("https://example.com/a b"))
    }

    @Test
    fun calculatesProgressAndRemainingTimeWithLongByteCounts() {
        val torrent = FakeDownloadEngine.samples(0).first { it.protocol == Protocol.BITTORRENT }
        assertEquals(0.23f, requireNotNull(torrent.progress), 0.0001f)
        assertEquals(4158L, torrent.remainingSeconds)
        assertNull(torrent.copy(totalBytes = null).progress)
        assertNull(torrent.copy(downloadSpeed = 0).remainingSeconds)
        assertEquals(1f, requireNotNull(torrent.copy(state = DownloadState.COMPLETED).progress), 0f)
    }

    @Test
    fun nativeUpdatesKeepTheDurableExportRecord() {
        val original = FakeDownloadEngine.samples(0).first { it.protocol == Protocol.BITTORRENT }.copy(
            exportStatus = "SAVED", exportManifest = "[\"file.bin\"]",
            exportLocation = "Downloads/Octet/file.bin", exportUris = "[\"content://downloads/file\"]",
        )
        val update = TransferUpdate(
            original.id, DownloadState.SEEDING, original.displayName, 100, 100, 0,
            null, "/private/staging", uploadedBytes = 200,
        ).applyTo(original)
        assertEquals("SAVED", update.exportStatus)
        assertEquals(original.exportManifest, update.exportManifest)
        assertEquals(original.exportUris, update.exportUris)
        assertEquals(original.exportLocation, update.exportLocation)
        assertEquals(200L, update.uploadedBytes)
    }

    @Test
    fun simulatedQueueSupportsPauseAndResume() {
        val engine = FakeDownloadEngine()
        val source = requireNotNull(DownloadSource.fromLink("https://example.com/file"))
        val queued = engine.enqueue(source)
        assertNotEquals(queued.id, engine.enqueue(source).id)
        assertEquals(DownloadState.QUEUED, queued.state)
        val active = queued.copy(state = DownloadState.DOWNLOADING, downloadSpeed = 10, uploadSpeed = 5)
        val paused = engine.pause(active)
        assertEquals(DownloadState.PAUSED, paused.state)
        assertEquals(0L, paused.downloadSpeed)
        assertEquals(0L, paused.uploadSpeed)
        assertEquals(queued, engine.resume(paused))
        val completed = active.copy(state = DownloadState.COMPLETED)
        assertTrue(completed.state.isHistory)
        assertEquals(completed, engine.pause(completed))
    }
}
