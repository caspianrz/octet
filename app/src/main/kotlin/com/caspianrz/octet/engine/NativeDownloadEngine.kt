package com.caspianrz.octet.engine

import com.caspianrz.octet.model.Download
import com.caspianrz.octet.model.DownloadSource
import com.caspianrz.octet.model.DownloadState
import com.caspianrz.octet.model.Protocol
import android.content.ContentResolver
import android.net.Uri
import com.caspianrz.octet.model.FilePriority
import com.caspianrz.octet.model.TorrentDetails
import com.caspianrz.octet.model.TorrentFile
import com.caspianrz.octet.model.TorrentPeer
import com.caspianrz.octet.model.TorrentSettings
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Comparator
import java.util.UUID

/** Application-owned adapter. The repository serializes calls on its I/O dispatcher. */
class NativeDownloadEngine(
    private val directory: File,
    private val resolver: ContentResolver? = null,
) : DownloadEngine {
    private val fake = FakeDownloadEngine()
    private var initialized = false
    private var networkAllowed = true
    private var torrentSettings = TorrentSettings()
    private val sources = File(directory, "torrent-sources")

    override fun enqueue(source: DownloadSource): Download =
        if (source.protocol != Protocol.FTP) {
            Download(
                id = when {
                    source.protocol != Protocol.BITTORRENT -> ""
                    source.selectFiles -> "bt-select-"
                    else -> "bt-"
                } + UUID.randomUUID(),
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
        val id = download.id.encodeToByteArray()
        val source = download.sourceUri.encodeToByteArray()
        val name = download.displayName.encodeToByteArray()
        val added = if (download.protocol == Protocol.BITTORRENT) {
            val metadata = if (download.sourceUri.startsWith("magnet:", ignoreCase = true)) null else readTorrent(download)
            val settings = torrentSettings
            NativeEngine.addTorrent(id, source, name, metadata, download.id.startsWith("bt-select-"),
                settings.seed, settings.ratio ?: 0.0, settings.seedSeconds ?: 0)
        } else {
            NativeEngine.add(id, source, name)
        }
        if (!added) throw IOException("Could not start the native transfer")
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

    override fun removeTorrent(id: String, deleteFiles: Boolean, inSession: Boolean) {
        if (inSession) {
            command(Command.REMOVE, id, deleteFiles)
            val deadline = System.nanoTime() + 8_000_000_000
            var removed = false
            while (System.nanoTime() < deadline) {
                val task = poll(false).firstOrNull { it.id == id }
                if (task == null) {
                    removed = true
                    break
                }
                Thread.sleep(50)
            }
            if (!removed) throw IOException("Octet could not confirm torrent removal")
        } else if (deleteFiles) {
            if (!TorrentId.matches(id)) throw IOException("Unknown torrent directory")
            val path = File(directory, "torrent-$id").toPath()
            if (Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                Files.walk(path).use { paths ->
                    paths.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) }
                }
            }
        }
        File(sources, id).delete()
    }

    override fun setNetworkAllowed(allowed: Boolean) {
        networkAllowed = allowed
        if (initialized) applyNetworkPolicy()
    }

    private fun applyNetworkPolicy() {
        if (!NativeEngine.setNetworkAllowed(networkAllowed)) throw IOException("Could not update network policy")
    }

    override fun configureTorrents(settings: TorrentSettings) {
        torrentSettings = settings
        if (initialized) applyTorrentSettings()
    }

    override fun priorities(id: String, values: Map<Int, FilePriority>) {
        val pairs = IntArray(values.size * 2)
        values.entries.forEachIndexed { index, (file, priority) ->
            pairs[index * 2] = file
            pairs[index * 2 + 1] = priority.ordinal
        }
        if (!NativeEngine.priorities(id.encodeToByteArray(), pairs)) throw IOException("Could not set file priorities")
    }

    override fun recheck(id: String) = command(Command.RECHECK, id)

    override fun reannounce(id: String) = command(Command.REANNOUNCE, id)

    override fun torrentOptions(id: String, sequential: Boolean, settings: TorrentSettings) {
        if (!NativeEngine.torrentOptions(id.encodeToByteArray(), sequential, settings.seed, settings.ratio ?: 0.0,
                settings.seedSeconds ?: 0)) throw IOException("Could not set torrent options")
    }

    override fun torrentDetails(id: String, advanced: Boolean): TorrentDetails? {
        if (!initialized) return null
        val data = NativeEngine.torrentDetails(id.encodeToByteArray(), advanced)
        if (data.isEmpty()) return null
        var position = 0
        fun next() = data[position++].decodeToString()
        return TorrentDetails(
            v1 = next(), v2 = next(), size = next().toLong(), pieceSize = next().toInt(), pieces = next().toInt(),
            privateTorrent = next() == "1", sequential = next() == "1",
            files = List(next().toInt()) {
                TorrentFile(next().toInt(), next(), next().toLong(), next().toLong(), FilePriority.entries[next().toInt()])
            },
            trackers = List(next().toInt()) { next() },
            peers = List(next().toInt()) {
                TorrentPeer(next(), next(), next().toLong(), next().toLong(), next().toFloat(), next() == "1")
            },
        )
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
                uploadedBytes = field(9).toLong(),
                uploadSpeed = field(10).toLong(),
                peers = field(11).toInt(),
                seeds = field(12).toInt(),
                ratio = field(13).toDoubleOrNull(),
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
        applyNetworkPolicy()
        applyTorrentSettings()
    }

    private fun applyTorrentSettings() {
        val settings = torrentSettings
        if (!NativeEngine.configureTorrents(settings.dht, settings.pex, settings.lsd, settings.peers,
                settings.active, settings.downloadLimit, settings.uploadLimit)) {
            throw IOException("Could not configure BitTorrent")
        }
    }

    private fun readTorrent(download: Download): ByteArray {
        val input = Uri.parse(download.sourceUri)
        if (input.scheme != ContentResolver.SCHEME_CONTENT) throw IOException("Choose a torrent document")
        if (!sources.mkdirs() && !sources.isDirectory) throw IOException("Torrent storage is unavailable")
        val saved = File(sources, download.id)
        val data = try {
            val stream = if (saved.isFile) saved.inputStream() else resolver?.openInputStream(input)
            stream?.use {
                val output = java.io.ByteArrayOutputStream()
                val block = ByteArray(16384)
                while (true) {
                    val count = it.read(block)
                    if (count < 0) break
                    if (output.size() + count > MetadataLimit) throw IOException("The torrent document exceeds 8 MiB")
                    output.write(block, 0, count)
                }
                output.toByteArray()
            } ?: throw IOException("Could not open the torrent document")
        } catch (error: SecurityException) {
            throw IOException("Octet cannot read the torrent document", error)
        }
        if (data.isEmpty()) throw IOException("The torrent document is empty")
        if (!saved.isFile) {
            val temporary = File(sources, "${download.id}.tmp")
            temporary.writeBytes(data)
            if (!temporary.renameTo(saved)) throw IOException("Could not preserve the torrent document")
        }
        return data
    }

    private fun command(action: Command, id: String, deleteFiles: Boolean = false) {
        if (!initialized || !NativeEngine.command(action.ordinal, id.encodeToByteArray(), deleteFiles)) {
            throw IOException("Could not update the native transfer")
        }
    }

    private enum class Command { PAUSE, RESUME, CANCEL, RETRY, REMOVE, RECHECK, REANNOUNCE }

    private companion object {
        val TorrentId = Regex("bt-(select-)?[a-f0-9-]{36}")
        const val Fields = 14
        const val MetadataLimit = 8 * 1024 * 1024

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
            11 -> "The torrent metadata or magnet link is invalid."
            12 -> "This torrent is already in Octet."
            else -> "The download engine could not start this transfer."
        }
    }
}
