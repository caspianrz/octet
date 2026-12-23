package com.caspianrz.octet.notifications

import com.caspianrz.octet.model.Download
import com.caspianrz.octet.model.DownloadState

internal enum class NoticePhase {
    TRANSFER, SAVING, SAVED, EXPORT_FAILED, FAILED, CANCELLED;

    val terminal: Boolean get() = this == SAVED || this == EXPORT_FAILED ||
        this == FAILED || this == CANCELLED
}

internal data class TransferNotice(
    val title: String,
    val phase: NoticePhase,
    val status: String,
    val detail: String?,
    val downloaded: Long,
    val total: Long?,
    val percent: Int?,
    val showProgress: Boolean,
    val legacyUnsaved: Boolean = false,
) {
    companion object {
        fun from(download: Download): TransferNotice {
            val received = download.downloadedBytes.coerceAtLeast(0)
            val total = download.totalBytes?.takeIf { it > 0 }
            // Scale to a percentage instead of narrowing long byte counts to Int.
            val percent = total?.let { ((received.toDouble() / it) * 100).coerceIn(0.0, 100.0).toInt() }
            val transferFinished = download.state == DownloadState.COMPLETED ||
                download.state == DownloadState.SEEDING
            val phase = when {
                download.state == DownloadState.FAILED -> NoticePhase.FAILED
                download.state == DownloadState.CANCELLED -> NoticePhase.CANCELLED
                transferFinished -> when (download.exportStatus) {
                    "SAVED" -> NoticePhase.SAVED
                    "FAILED" -> NoticePhase.EXPORT_FAILED
                    else -> NoticePhase.SAVING
                }
                else -> NoticePhase.TRANSFER
            }
            val status = when (phase) {
                NoticePhase.TRANSFER -> download.state.label
                NoticePhase.SAVING -> "Saving to destination"
                NoticePhase.SAVED -> "Saved"
                NoticePhase.EXPORT_FAILED -> "Could not save — retry in Octet"
                NoticePhase.FAILED -> "Download failed"
                NoticePhase.CANCELLED -> "Cancelled"
            }
            val detail = when (phase) {
                NoticePhase.SAVED -> download.exportLocation
                NoticePhase.EXPORT_FAILED -> download.exportError
                NoticePhase.FAILED -> download.error
                else -> null
            }
            val idle = download.state == DownloadState.PAUSED ||
                download.state == DownloadState.WAITING_FOR_NETWORK ||
                download.state == DownloadState.AWAITING_FILE_SELECTION
            return TransferNotice(
                title = download.displayName,
                phase = phase,
                status = status,
                detail = detail,
                downloaded = received,
                total = total,
                percent = if (phase == NoticePhase.TRANSFER) percent else null,
                showProgress = !phase.terminal && !(phase == NoticePhase.TRANSFER && idle && total == null),
                legacyUnsaved = transferFinished && download.exportStatus == null,
            )
        }
    }
}
