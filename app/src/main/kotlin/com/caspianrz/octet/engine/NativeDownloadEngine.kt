package com.caspianrz.octet.engine

import com.caspianrz.octet.model.Download
import com.caspianrz.octet.model.DownloadSource
import com.caspianrz.octet.model.DownloadState
import com.caspianrz.octet.model.Protocol
import java.io.File
import java.io.IOException
import java.util.UUID

/** Application-owned adapter. The repository serializes calls on its I/O dispatcher. */
class NativeDownloadEngine(private val directory: File) : DownloadEngine {
    private val fake = FakeDownloadEngine()
    private var initialized = false

    override fun enqueue(source: DownloadSource): Download =
        if (source.protocol == Protocol.HTTP) {
            Download(
                id = UUID.randomUUID().toString(),
                displayName = source.name,
                sourceUri = source.uri,
                protocol = source.protocol,
                state = DownloadState.QUEUED,
                createdAtMillis = System.currentTimeMillis(),
            )
        } else {
            fake.enqueue(source)
        }

    override fun start(download: Download) {
        initialize()
        if (!NativeEngine.add(
                download.id.encodeToByteArray(),
                download.sourceUri.encodeToByteArray(),
                download.displayName.encodeToByteArray(),
            )
        ) throw IOException("Could not start the native transfer")
    }

    override fun pause(download: Download): Download {
        if (download.isSimulated) return fake.pause(download)
        command(Command.PAUSE, download.id)
        return download
    }

    override fun resume(download: Download): Download {
        if (download.isSimulated) return fake.resume(download)
        command(Command.RESUME, download.id)
        return download
    }

    override fun retry(download: Download, inSession: Boolean): Download {
        if (inSession) {
            command(Command.RETRY, download.id)
            return download
        }
        val queued = download.copy(
            state = DownloadState.QUEUED, downloadedBytes = 0, totalBytes = null,
            downloadSpeed = 0, error = null,
        )
        start(queued)
        return queued
    }

    override fun cancel(download: Download): Download {
        if (download.isSimulated) return super.cancel(download)
        command(Command.CANCEL, download.id)
        return download
    }

    override fun remove(id: String) {
        if (initialized) command(Command.REMOVE, id)
    }

    override fun poll(changedOnly: Boolean): List<TransferUpdate> {
        if (!initialized) return emptyList()
        val values = NativeEngine.transfers(changedOnly)
        return List(values.size / Fields) { index ->
            val start = index * Fields
            fun field(offset: Int) = values[start + offset].decodeToString()
            TransferUpdate(
                id = field(0),
                state = DownloadState.valueOf(field(1)),
                displayName = field(2),
                totalBytes = field(3).toLongOrNull(),
                downloadedBytes = field(4).toLong(),
                downloadSpeed = field(5).toLong(),
                error = errorMessage(field(6).toInt(), field(7).toInt()),
                destination = field(8).ifBlank { null },
            )
        }
    }

    private fun initialize() {
        if (initialized) return
        if (!directory.mkdirs() && !directory.isDirectory) throw IOException("Download storage is unavailable")
        // A previous process may have stopped before its native destructors ran.
        directory.listFiles { file -> file.isDirectory && file.name.startsWith("transfer-") }
            ?.forEach { transfer ->
                File(transfer, ".part").delete()
                transfer.delete()
            }
        val caDirectory = listOf(
            File("/apex/com.android.conscrypt/cacerts"),
            File("/system/etc/security/cacerts"),
        ).firstOrNull { it.list()?.isNotEmpty() == true }
            ?: throw IOException("Android certificate store is unavailable")
        try {
            NativeEngine.initialize(directory.absolutePath.encodeToByteArray(), caDirectory.path.encodeToByteArray())
        } catch (error: LinkageError) {
            throw IOException("Download engine unavailable", error)
        }
        initialized = true
    }

    private fun command(action: Command, id: String) {
        if (!initialized || !NativeEngine.command(action.ordinal, id.encodeToByteArray(), false)) {
            throw IOException("Could not update the native transfer")
        }
    }

    private enum class Command { PAUSE, RESUME, CANCEL, RETRY, REMOVE }

    private companion object {
        const val Fields = 9

        fun errorMessage(code: Int, status: Int): String? = when (code) {
            0, 9 -> null
            1 -> "The network transfer was interrupted."
            2 -> if (status > 0) "The server returned an invalid response (HTTP $status)."
                 else "The server returned an invalid HTTP response."
            3 -> "The secure connection could not be verified or established."
            4 -> "Octet could not write the download file."
            5 -> "There is insufficient storage for this download."
            6 -> "Enter a valid HTTP or HTTPS address without embedded credentials."
            7 -> "The server returned an invalid byte range."
            8 -> "The file changed on the server."
            else -> "The download engine could not start this transfer."
        }
    }
}
