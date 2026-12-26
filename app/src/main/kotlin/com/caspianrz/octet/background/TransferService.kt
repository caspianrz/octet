package com.caspianrz.octet.background

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.caspianrz.octet.MainActivity
import com.caspianrz.octet.OctetApplication
import com.caspianrz.octet.notifications.DownloadNotifications
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Keeps the application's single native engine/process alive for real transfers.
 * It never creates a second repository, starts at boot, or silently restarts
 * a process after a user stop. */
class TransferService : Service() {
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val app get() = application as OctetApplication
    private var promoted = false
    private var startId = 0
    private var work: TransferWork? = null
    private lateinit var manager: NotificationManager
    private lateinit var wakeLock: PowerManager.WakeLock

    override fun onCreate() {
        super.onCreate()
        manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(
            CHANNEL, "Background downloads", NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Keeps Octet running while transfers or saves are active"
            setShowBadge(false)
        })
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Octet:Transfers").apply { setReferenceCounted(false) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        this.startId = startId
        if (!promoted) {
            if (!scope.isActive) scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            try {
                val initial = notification("Preparing downloads…")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                    startForeground(NOTIFICATION, initial, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                else startForeground(NOTIFICATION, initial)
            } catch (error: RuntimeException) {
                app.foregroundTransfers.failed(this, error)
                stopSelf()
                return START_NOT_STICKY
            }
            promoted = true
            work = app.repository.foregroundWork.value
            updateWakeLock()
            app.foregroundTransfers.promoted(this)
            scope.launch {
                combine(app.repository.foregroundWork, app.foregroundTransfers.pendingCommands) { snapshot, _ -> snapshot }
                    .collectLatest { _ ->
                        // Read both latest values: a command can have completed
                        // before a combined emission reaches this collector.
                        work = app.repository.foregroundWork.value
                        val current = work
                        if (mayStopForeground(current, app.foregroundTransfers.pendingCommands.value)) {
                            finishIfIdle()
                        } else {
                            updateWakeLock()
                            if (DownloadNotifications.canPost(this@TransferService)) {
                                updateNotification(current)
                            }
                            if (current == null && app.foregroundTransfers.pendingCommands.value == 0) {
                                // A failed initial database read is not proof
                                // of live work. Don't retain a stranded service.
                                delay(10_000)
                                if (app.repository.foregroundWork.value == null &&
                                    app.foregroundTransfers.pendingCommands.value == 0) finishIfIdle()
                            }
                        }
                    }
            }
            scope.launch {
                while (isActive) {
                    delay(60_000)
                    if (promoted && needsWakeLock()) wakeLock.acquire(WAKE_LOCK_MS)
                }
            }
        } else if (mayStopForeground(
            app.repository.foregroundWork.value, app.foregroundTransfers.pendingCommands.value,
        )) {
            finishIfIdle()
        }
        return START_NOT_STICKY
    }

    private fun summary(work: TransferWork?): String {
        if (work == null || !work.active) return "Preparing downloads…"
        return buildList {
            if (work.transferring > 0) add("${work.transferring} transferring")
            if (work.saving > 0) add("${work.saving} saving")
            if (work.seeding > 0) add("${work.seeding} seeding")
            if (work.waiting > 0) add("${work.waiting} waiting for network")
            if (work.starting > 0) add("Updating transfers")
        }.joinToString(" · ")
    }

    private fun notification(message: String): Notification {
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL)
            .setContentTitle("Octet background downloads")
            .setContentText(message)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentIntent(open)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .build()
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun updateNotification(current: TransferWork?) {
        // Permission may be revoked between canPost() and notify().
        try { manager.notify(NOTIFICATION, notification(summary(current))) }
        catch (_: SecurityException) { }
    }

    private fun needsWakeLock(): Boolean =
        needsForegroundWakeLock(work, app.foregroundTransfers.pendingCommands.value)

    private fun updateWakeLock() {
        if (needsWakeLock()) {
            if (!wakeLock.isHeld) wakeLock.acquire(WAKE_LOCK_MS)
        } else releaseWakeLock()
    }

    private fun releaseWakeLock() {
        // The bounded timeout may release the lock concurrently.
        if (wakeLock.isHeld) runCatching { wakeLock.release() }
    }

    private fun finishIfIdle() {
        if (!stopSelfResult(startId)) return
        finishForeground()
    }

    private fun finishForeground() {
        if (!promoted) return
        promoted = false
        releaseWakeLock()
        app.foregroundTransfers.stopped(this)
        stopForeground(STOP_FOREGROUND_REMOVE)
        scope.cancel()
    }

    // Android 15+ dataSync services have a six-hour background budget.
    // Demote immediately; the repository suspends unprotected work.
    override fun onTimeout(startId: Int, fgsType: Int) {
        finishForeground()
        stopSelf()
        app.notifications.backgroundLimitReached()
    }

    override fun onDestroy() {
        finishForeground()
        scope.cancel()
        releaseWakeLock()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "background_downloads"
        private const val NOTIFICATION = 102
        private const val WAKE_LOCK_MS = 10 * 60 * 1000L
    }
}
