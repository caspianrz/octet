package com.caspianrz.octet

import com.caspianrz.octet.model.Download
import com.caspianrz.octet.model.DownloadState
import com.caspianrz.octet.model.Protocol
import com.caspianrz.octet.notifications.NoticePhase
import com.caspianrz.octet.notifications.TransferNotice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferNoticeTest {
    private val download = Download(
        id = "http-example",
        displayName = "archive.zip",
        sourceUri = "https://example.com/archive.zip",
        protocol = Protocol.HTTP,
        state = DownloadState.DOWNLOADING,
        totalBytes = 10_000_000_000,
        downloadedBytes = 3_000_000_000,
        createdAtMillis = 0,
    )

    @Test
    fun scalesLargeByteCountsWithoutOverflow() {
        val notice = TransferNotice.from(download)
        assertEquals(3_000_000_000L, notice.downloaded)
        assertEquals(10_000_000_000L, notice.total)
        assertEquals(30, notice.percent)
        assertTrue(notice.showProgress)
        assertEquals(NoticePhase.TRANSFER, notice.phase)
        assertEquals(100, TransferNotice.from(download.copy(downloadedBytes = Long.MAX_VALUE)).percent)
    }

    @Test
    fun unknownTotalIsIndeterminateExceptWhenPaused() {
        val unknown = download.copy(totalBytes = null)
        assertNull(TransferNotice.from(unknown).percent)
        assertTrue(TransferNotice.from(unknown).showProgress)
        assertFalse(TransferNotice.from(unknown.copy(state = DownloadState.PAUSED)).showProgress)
    }

    @Test
    fun marksCompletionOnlyAfterExportAndReportsExportError() {
        val received = download.copy(state = DownloadState.COMPLETED)
        val pending = TransferNotice.from(received.copy(exportStatus = "PENDING"))
        assertEquals(NoticePhase.SAVING, pending.phase)
        assertFalse(pending.phase.terminal)
        assertTrue(pending.showProgress)
        assertTrue(TransferNotice.from(received).legacyUnsaved)
        val saved = TransferNotice.from(received.copy(exportStatus = "SAVED", exportLocation = "Downloads/archive.zip"))
        assertEquals(NoticePhase.SAVED, saved.phase)
        assertEquals("Downloads/archive.zip", saved.detail)
        assertFalse(saved.showProgress)
        val failed = TransferNotice.from(received.copy(exportStatus = "FAILED", exportError = "Permission revoked"))
        assertEquals(NoticePhase.EXPORT_FAILED, failed.phase)
        assertTrue(failed.phase.terminal)
        assertTrue(failed.status.contains("retry"))
        assertEquals("Permission revoked", failed.detail)
    }

    @Test
    fun seedingAndTransferTerminalStatesAreReportedAccurately() {
        val seeding = TransferNotice.from(download.copy(state = DownloadState.SEEDING, exportStatus = "SAVED"))
        assertEquals(NoticePhase.SAVED, seeding.phase)
        val failure = TransferNotice.from(download.copy(state = DownloadState.FAILED, error = "Connection lost"))
        assertEquals(NoticePhase.FAILED, failure.phase)
        assertEquals("Connection lost", failure.detail)
        assertFalse(failure.showProgress)
        assertEquals(NoticePhase.CANCELLED, TransferNotice.from(download.copy(state = DownloadState.CANCELLED)).phase)
    }
}
