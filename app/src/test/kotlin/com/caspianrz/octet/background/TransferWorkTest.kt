package com.caspianrz.octet.background

import com.caspianrz.octet.model.Download
import com.caspianrz.octet.model.DownloadState
import com.caspianrz.octet.model.Protocol
import org.junit.Assert.*
import org.junit.Test

class TransferWorkTest {
    private fun task(state: DownloadState, id: String = "http-1", protocol: Protocol = Protocol.HTTP,
        export: String? = null) =
        Download(id, "test", "https://example.com/file", protocol, state,
            createdAtMillis = 0, exportStatus = export)

    @Test fun activeHttpAndTorrentWorkKeepsServiceAndWakeLock() {
        val work = TransferWork.from(listOf(
            task(DownloadState.DOWNLOADING),
            task(DownloadState.FETCHING_METADATA, "bt-1", Protocol.BITTORRENT),
            task(DownloadState.SEEDING, "bt-2", Protocol.BITTORRENT, "SAVED"),
            task(DownloadState.COMPLETED, "http-2", export = "SAVING"),
        ))
        assertEquals(2, work.transferring)
        assertEquals(1, work.seeding)
        assertEquals(1, work.saving)
        assertTrue(work.active)
        assertTrue(work.needsWakeLock)
    }

    @Test fun idleAndSimulatedTasksDoNotKeepServiceAlive() {
        val work = TransferWork.from(listOf(
            task(DownloadState.PAUSED),
            task(DownloadState.AWAITING_FILE_SELECTION, "bt-1", Protocol.BITTORRENT),
            task(DownloadState.COMPLETED, export = "SAVED"),
            task(DownloadState.COMPLETED, export = "FAILED"),
            task(DownloadState.FAILED),
            task(DownloadState.CANCELLED),
            task(DownloadState.DOWNLOADING, "sample-http"),
            task(DownloadState.QUEUED, "ftp-1", Protocol.FTP),
        ))
        assertFalse(work.active)
        assertFalse(work.needsWakeLock)
    }

    @Test fun waitingForWifiKeepsServiceButReleasesWakeLock() {
        val work = TransferWork.from(listOf(task(DownloadState.WAITING_FOR_NETWORK)))
        assertEquals(1, work.waiting)
        assertTrue(work.active)
        assertFalse(work.needsWakeLock)
        assertTrue(work.copy(saving = 1).needsWakeLock)
        val recoveredSave = TransferWork.from(listOf(task(DownloadState.COMPLETED)))
        assertEquals(1, recoveredSave.saving)
        assertTrue(recoveredSave.active)
    }

    @Test fun initializationAndUserCommandCannotRaceIdleServiceStop() {
        assertFalse(mayStopForeground(null, 0))
        assertTrue(needsForegroundWakeLock(null, 0))
        assertFalse(mayStopForeground(TransferWork(), 1))
        assertTrue(needsForegroundWakeLock(TransferWork(), 1))
        assertFalse(mayStopForeground(TransferWork(waiting = 1), 0))
        assertFalse(needsForegroundWakeLock(TransferWork(waiting = 1), 0))
        assertTrue(mayStopForeground(TransferWork(), 0))
        assertFalse(needsForegroundWakeLock(TransferWork(), 0))
    }

    @Test fun nativeCommandReservationSurvivesOldSnapshotAndExpiresNoOp() {
        var time = 0L
        val pending = PendingNativeWork { time }
        pending.reserve(task(DownloadState.PAUSED))
        pending.observe("http-1", DownloadState.PAUSED)
        assertEquals(1, pending.count())
        assertTrue(TransferWork(starting = pending.count()).active)
        pending.observe("http-1", DownloadState.DOWNLOADING)
        assertEquals(0, pending.count())
        pending.reserve(task(DownloadState.FAILED))
        time = 9_999_999_999
        assertEquals(1, pending.count())
        time++
        assertEquals(0, pending.count())
        pending.reserve(task(DownloadState.PAUSED, "sample-http"))
        assertEquals(0, pending.count())
    }
}
