package com.caspianrz.octet.background

import com.caspianrz.octet.model.Download
import com.caspianrz.octet.model.DownloadState

/** Only real work keeps the foreground service alive. Waiting for Wi-Fi
 * retains the service for automatic recovery, but does not keep the CPU awake. */
internal data class TransferWork(
    val transferring: Int = 0,
    val waiting: Int = 0,
    val saving: Int = 0,
    val seeding: Int = 0,
    val starting: Int = 0,
) {
    val active: Boolean get() = transferring > 0 || waiting > 0 || saving > 0 || seeding > 0 || starting > 0
    val needsWakeLock: Boolean get() = transferring > 0 || saving > 0 || seeding > 0 || starting > 0

    companion object {
        fun from(downloads: List<Download>): TransferWork {
            var transferring = 0
            var waiting = 0
            var saving = 0
            var seeding = 0
            for (download in downloads) {
                if (download.isSimulated) continue
                when (download.state) {
                    DownloadState.QUEUED, DownloadState.RESOLVING, DownloadState.DOWNLOADING,
                    DownloadState.FETCHING_METADATA, DownloadState.RETRYING,
                    DownloadState.FINALIZING, DownloadState.CHECKING -> transferring++
                    DownloadState.WAITING_FOR_NETWORK -> waiting++
                    DownloadState.SEEDING -> seeding++
                    else -> Unit
                }
                if (download.exportStatus == "PENDING" || download.exportStatus == "SAVING" ||
                    ((download.state == DownloadState.COMPLETED || download.state == DownloadState.SEEDING) &&
                        download.exportStatus == null)) saving++
            }
            return TransferWork(transferring, waiting, saving, seeding)
        }
    }
}

/** Native commands are queued asynchronously. Keep a short reservation
 * until an actual new state arrives (or no-op commands expire). */
internal class PendingNativeWork(
    private val nowNanos: () -> Long = System::nanoTime,
) {
    private data class Pending(val previous: DownloadState, val atNanos: Long)
    private val entries = mutableMapOf<String, Pending>()

    fun reserve(download: Download) {
        if (!download.isSimulated) entries[download.id] = Pending(download.state, nowNanos())
    }

    fun observe(id: String, state: DownloadState) {
        if (entries[id]?.previous != state) entries.remove(id)
    }

    fun remove(id: String) { entries.remove(id) }

    fun count(): Int {
        val now = nowNanos()
        entries.values.removeAll { now - it.atNanos >= 10_000_000_000L }
        return entries.size
    }
}

/** A missing initial snapshot is not an idle one. */
internal fun mayStopForeground(work: TransferWork?, pendingCommands: Int): Boolean =
    work != null && !work.active && pendingCommands == 0

internal fun needsForegroundWakeLock(work: TransferWork?, pendingCommands: Int): Boolean =
    work == null || work.needsWakeLock || pendingCommands > 0
