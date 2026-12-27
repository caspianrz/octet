package com.caspianrz.octet.notifications

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.text.format.Formatter
import com.caspianrz.octet.MainActivity
import com.caspianrz.octet.model.Download

/**
 * Per-transfer progress and result notifications; the separate TransferService owns
 * Android foreground execution and its aggregate notification.
 */
class DownloadNotifications(context: Context) {
    private val context = context.applicationContext
    private val manager = this.context.getSystemService(NotificationManager::class.java)
    private var latest: Map<String, TransferNotice>? = null
    private val posted = mutableMapOf<String, Posted>()

    private data class Posted(val notice: TransferNotice, val atMillis: Long)

    init {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Downloads", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Download progress and results"
                setShowBadge(false)
            },
        )
    }

    /** Call on each repository emission. The initial collection never replays history. */
    @Synchronized
    fun update(downloads: List<Download>) {
        val current = downloads.asSequence().filterNot(Download::isSimulated)
            .associate { it.id to TransferNotice.from(it) }
        val previous = latest
        latest = current
        if (previous == null) {
            // A process killed during a transfer may have left an obsolete progress notification.
            manager.activeNotifications.filter {
                it.id == NOTIFICATION_ID && it.tag != null &&
                    it.notification.channelId == CHANNEL_ID &&
                    (it.notification.flags and Notification.FLAG_ONGOING_EVENT) != 0 &&
                    (current[it.tag]?.let { notice -> !notice.phase.terminal && !notice.legacyUnsaved } != true)
            }.forEach { manager.cancel(it.tag, NOTIFICATION_ID) }
        } else {
            for (id in previous.keys - current.keys) {
                manager.cancel(id, NOTIFICATION_ID)
                posted.remove(id)
            }
        }
        if (!canPost(context)) {
            posted.clear()
            return
        }
        for ((id, notice) in current) {
            val old = previous?.get(id)
            if (notice.phase.terminal) {
                if (previous != null && old?.phase != notice.phase) publish(id, notice)
            } else if (!notice.legacyUnsaved || old?.legacyUnsaved == false) {
                publishProgress(id, notice)
            }
        }
    }

    /** Call after granting permission or returning from notification settings. */
    @Synchronized
    fun refresh() {
        if (!canPost(context)) {
            posted.clear()
            return
        }
        latest?.forEach { (id, notice) ->
            if (!notice.phase.terminal && !notice.legacyUnsaved && id !in posted) publish(id, notice)
        }
    }

    @SuppressLint("MissingPermission")
    fun backgroundLimitReached() {
        if (!canPost(context)) return
        val openApp = PendingIntent.getActivity(context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        try {
            manager.notify(103, Notification.Builder(context, CHANNEL_ID)
                .setContentTitle("Background download limit reached")
                .setContentText("Open Octet to continue downloads and saving.")
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentIntent(openApp)
                .setAutoCancel(true)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .build())
        } catch (_: SecurityException) { }
    }

    private fun publishProgress(id: String, notice: TransferNotice) {
        val last = posted[id]
        if (last == null || last.notice.status != notice.status ||
            last.notice.phase != notice.phase ||
            (last.notice != notice && SystemClock.elapsedRealtime() - last.atMillis >= UPDATE_INTERVAL_MS)
        ) {
            publish(id, notice)
        }
    }

    @SuppressLint("MissingPermission") // Checked immediately before notifying; permission can still be revoked.
    private fun publish(id: String, notice: TransferNotice) {
        if (!canPost(context)) return
        val bytes = Formatter.formatFileSize(context, notice.downloaded)
        val amount = notice.total?.let { "$bytes / ${Formatter.formatFileSize(context, it)}" } ?: "$bytes downloaded"
        val body = "${notice.status} · $amount"
        val fullText = listOfNotNull(body, notice.detail).joinToString("\n")
        val openApp = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val terminal = notice.phase.terminal
        val builder = Notification.Builder(context, CHANNEL_ID)
            .setContentTitle(notice.title)
            .setContentText(body)
            .setSmallIcon(if (notice.phase == NoticePhase.SAVED) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_sys_download)
            .setContentIntent(openApp)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true)
            .setShowWhen(terminal)
            .setOngoing(!terminal)
            .setAutoCancel(terminal)
        if (notice.showProgress) {
            val percent = notice.percent
            builder.setProgress(if (percent == null) 0 else 100, percent ?: 0, percent == null)
        } else {
            builder.setProgress(0, 0, false)
            if (notice.detail != null) builder.setStyle(Notification.BigTextStyle().bigText(fullText))
        }
        try {
            manager.notify(id, NOTIFICATION_ID, builder.build())
            posted[id] = Posted(notice, SystemClock.elapsedRealtime())
        } catch (_: SecurityException) {
            // Revocation between the check and notify must not interrupt transfers.
        }
    }

    companion object {
        private const val CHANNEL_ID = "download_progress"
        private const val NOTIFICATION_ID = 101
        private const val UPDATE_INTERVAL_MS = 1_000L

        fun permissionRequired(context: Context): Boolean =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED

        fun canPost(context: Context): Boolean = !permissionRequired(context) &&
            context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()

        fun settingsIntent(context: Context): Intent =
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    }
}
