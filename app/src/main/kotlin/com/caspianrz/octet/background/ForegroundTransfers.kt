package com.caspianrz.octet.background

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

internal class BackgroundStartException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Main-thread owner of the foreground lease and user-command reservations.
 * A reservation prevents the service from stopping before Room records a
 * newly requested transfer. Only visible UI requests initiate service starts. */
internal class ForegroundTransfers(private val context: Context) {
    private val pending = MutableStateFlow(0)
    val pendingCommands = pending.asStateFlow()
    private val allowed = MutableStateFlow(false)
    val executionAllowed = allowed.asStateFlow()
    private var visible = 0
    private var owner: TransferService? = null
    private var starting: CompletableDeferred<Unit>? = null
    private var requestedAtNanos = 0L

    fun activityStarted(work: TransferWork?) {
        visible++
        updateAllowed()
        ensureVisibleWork(work)
    }

    fun ensureVisibleWork(work: TransferWork?) {
        if (visible > 0 && work?.active == true) requestService()
    }

    fun activityStopped() {
        visible = (visible - 1).coerceAtLeast(0)
        updateAllowed()
    }

    suspend fun <T> protect(action: suspend () -> T): T =
        withContext(Dispatchers.Main.immediate + NonCancellable) {
            pending.value++
            try {
                val ready = requestService()
                if (withTimeoutOrNull(10_000) { ready.await(); true } != true) {
                    val error = BackgroundStartException("Android did not start background downloads. Reopen Octet and retry.")
                    if (starting === ready) starting = null
                    ready.completeExceptionally(error)
                    throw error
                }
                action()
            } finally {
                pending.value--
            }
        }

    private fun requestService(): CompletableDeferred<Unit> {
        if (owner != null) return CompletableDeferred(Unit)
        starting?.let {
            if (System.nanoTime() - requestedAtNanos < 10_000_000_000L) return it
            it.completeExceptionally(BackgroundStartException("Android did not start background downloads. Reopen Octet and retry."))
        }
        val ready = CompletableDeferred<Unit>()
        starting = ready
        requestedAtNanos = System.nanoTime()
        try {
            context.startForegroundService(Intent(context, TransferService::class.java))
        } catch (error: RuntimeException) {
            starting = null
            ready.completeExceptionally(BackgroundStartException("Android could not start background downloads. Reopen Octet and retry.", error))
        }
        return ready
    }

    fun promoted(service: TransferService) {
        owner = service
        updateAllowed()
        starting?.complete(Unit)
        starting = null
    }

    fun failed(service: TransferService, error: RuntimeException) {
        if (owner == service) owner = null
        updateAllowed()
        starting?.completeExceptionally(BackgroundStartException("Android could not start the foreground download service. Reopen Octet and retry.", error))
        starting = null
    }

    fun stopped(service: TransferService) {
        if (owner == service) owner = null
        updateAllowed()
    }

    private fun updateAllowed() {
        allowed.value = visible > 0 || owner != null
    }
}
