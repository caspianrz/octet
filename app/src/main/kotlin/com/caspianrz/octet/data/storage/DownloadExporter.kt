package com.caspianrz.octet.data.storage

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.AtomicFile
import android.webkit.MimeTypeMap
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale

internal class ExportSuspendedException : IOException("Background saving suspended")

data class ExportResult(val uris: List<String>, val location: String)

/**
 * Copies immutable, completed native payload files. Never removes originals (a torrent may
 * still be seeding). Call off the main thread. The private journal makes a successful export
 * repeatable even if the caller's database transaction was interrupted.
 */
class DownloadExporter(context: Context) {
    private val resolver = context.applicationContext.contentResolver
    private val journalDirectory = File(context.applicationContext.filesDir, "download-exports")

    private data class Entry(val uri: String, val label: String)
    private data class Journal(
        val tree: String?,
        val entries: MutableList<Entry> = mutableListOf(),
        var complete: Boolean = false,
        var location: String = "",
    )

    @Synchronized
    @Throws(IOException::class)
    fun export(id: String, stagingRoot: File, relativePaths: List<String>, treeUri: String? = null, permitted: () -> Boolean = { true }): ExportResult {
        fun checkPermission() { if (!permitted()) throw ExportSuspendedException() }
        checkPermission()
        val journalFile = journalFile(id)
        val previous = readJournal(journalFile)
        if (previous?.complete == true) return previous.result()

        // Each attempt is all-or-rollback for regular failures. A crash leaves the recorded
        // URIs for cleanup on the next attempt; a new destination is allowed after cleanup.
        if (previous != null) {
            rollback(previous, journalFile)
            journalFile.delete()
        }

        val staged = validateExportPaths(stagingRoot, relativePaths)
        if (treeUri == null && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            throw IOException("Choose a download folder in Settings to save files on this Android version.")
        }
        val tree = treeUri?.let(Uri::parse)
        if (tree != null && (!DocumentsContract.isTreeUri(tree) ||
                resolver.persistedUriPermissions.none { it.uri == tree && it.isReadPermission && it.isWritePermission })) {
            throw IOException("Download folder access was lost. Choose the folder again in Settings.")
        }
        val journal = Journal(treeUri)
        writeJournal(journalFile, journal)
        try {
            if (tree == null) {
                for (file in staged) {
                    checkPermission()
                    val entry = createMediaEntry(file.relative)
                    record(journal, journalFile, entry, media = true)
                    copy(file, Uri.parse(entry.uri), permitted)
                }
                checkPermission()
                // Files are invisible to other apps until every source has copied.
                journal.entries.forEach {
                    checkPermission()
                    val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                    if (resolver.update(Uri.parse(it.uri), values, null, null) != 1) {
                        throw IOException("Could not publish downloaded file.")
                    }
                }
            } else {
                val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                val directories = mutableMapOf("" to root)
                for (file in staged) {
                    checkPermission()
                    val parts = file.relative.split('/')
                    var prefix = ""
                    for (part in parts.dropLast(1)) {
                        val parent = directories.getValue(prefix)
                        prefix = if (prefix.isEmpty()) part else "$prefix/$part"
                        if (prefix !in directories) directories[prefix] = directory(tree, parent, part, directories.values + journal.entries.map { Uri.parse(it.uri) })
                    }
                    val entry = createSafEntry(tree, directories.getValue(prefix), parts.last(), directories.values + journal.entries.map { Uri.parse(it.uri) })
                    record(journal, journalFile, entry, media = false)
                    copy(file, Uri.parse(entry.uri), permitted)
                }
            }
            checkPermission()
            journal.location = if (journal.entries.size == 1) {
                journal.entries.single().label
            } else if (tree == null) {
                "Downloads/Octet"
            } else {
                "Selected download folder"
            }
            journal.complete = true
            writeJournal(journalFile, journal)
            return journal.result()
        } catch (error: Exception) {
            journal.complete = false
            // Best-effort cleanup; leave entries whose removal cannot be confirmed on disk.
            // Never reopen an existing user file, or delete an unknown document/parent folder.
            try {
                rollback(journal, journalFile)
                journalFile.delete()
            } catch (cleanup: Exception) {
                throw IOException("Could not finish saving or clean up all partial copies. Restore folder access and retry. Source files are kept.", error)
            }
            if (error is ExportSuspendedException) throw error
            throw IOException(
                if (error is SecurityException) "Download folder access was lost. Choose the folder again in Settings."
                else "Could not save download: ${error.message ?: "storage unavailable"}",
                error,
            )
        }
    }

    /** Return a durable success without re-opening local payloads, if an export already finished. */
    @Synchronized
    fun completed(id: String): ExportResult? = readJournal(journalFile(id))?.takeIf { it.complete }?.result()

    private fun Journal.result() = ExportResult(entries.map { it.uri }, location)

    private fun record(journal: Journal, file: AtomicFile, entry: Entry, media: Boolean) {
        journal.entries += entry
        try {
            writeJournal(file, journal)
        } catch (error: Exception) {
            // The provider created this URI but journaling failed; try to undo immediately.
            runCatching { delete(entry, media) }
            throw error
        }
    }

    private fun copy(source: StagedFile, target: Uri, permitted: () -> Boolean) {
        val copied = source.file.inputStream().use { input ->
            (resolver.openOutputStream(target, "wt") ?: throw IOException("Cannot open destination file.")).use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var total = 0L
                while (true) {
                    if (!permitted()) throw ExportSuspendedException()
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    total += count
                }
                total
            }
        }
        if (copied != source.length || source.file.length() != source.length) {
            throw IOException("Source file changed while saving: ${source.relative}")
        }
    }

    // Only invoked when SDK >= 29. MediaStore creates new rows/unique destination files;
    // no existing download row is queried for reuse or overwritten.
    @android.annotation.TargetApi(Build.VERSION_CODES.Q)
    private fun createMediaEntry(relative: String): Entry {
        val name = relative.substringAfterLast('/')
        val parent = relative.substringBeforeLast('/', "")
        val path = Environment.DIRECTORY_DOWNLOADS + "/Octet/" +
            if (parent.isEmpty()) "" else "$parent/"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType(name))
            put(MediaStore.MediaColumns.RELATIVE_PATH, path)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, values) ?: throw IOException("Cannot create file in Downloads.")
        // Query provider-assigned name because MediaStore resolves collisions itself.
        val label = runCatching {
            resolver.query(uri, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DISPLAY_NAME),
                null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0).orEmpty() + it.getString(1) else null
            }
        }.getOrNull() ?: "Downloads/Octet"
        return Entry(uri.toString(), label)
    }

    private data class Child(val id: String, val name: String, val mime: String)

    private fun children(tree: Uri, parent: Uri): List<Child> {
        val query = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent))
        val fields = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
        return resolver.query(query, fields, null, null, null)?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(Child(cursor.getString(0), cursor.getString(1), cursor.getString(2)))
            }
        } ?: throw IOException("Cannot read selected download folder.")
    }

    private fun directory(tree: Uri, parent: Uri, name: String, knownDocuments: Collection<Uri>): Uri {
        val children = children(tree, parent)
        children.firstOrNull { it.name == name && it.mime == DocumentsContract.Document.MIME_TYPE_DIR }?.let {
            if (it.id.isEmpty() || knownDocuments.any { known -> DocumentsContract.getDocumentId(known) == it.id }) {
                throw IOException("Folder provider returned an invalid child directory.")
            }
            return DocumentsContract.buildDocumentUriUsingTree(tree, it.id)
        }
        val available = availableName(name, children.map { it.name }.toSet(), directory = true)
        return createDocument(tree, parent, available, DocumentsContract.Document.MIME_TYPE_DIR, children, knownDocuments)
    }

    private fun createSafEntry(tree: Uri, parent: Uri, name: String, knownDocuments: Collection<Uri>): Entry {
        val children = children(tree, parent)
        val available = availableName(name, children.map { it.name }.toSet(), directory = false)
        val uri = createDocument(tree, parent, available, mimeType(name), children, knownDocuments)
        val actualName = runCatching {
            resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()
        // The provider may rename intermediate folders or apply its own naming rules.
        // Show its actual filename, not a guessed relative path.
        val label = actualName?.takeIf { it.isNotBlank() }?.let { "Selected download folder · $it" }
            ?: "Selected download folder"
        return Entry(uri.toString(), label)
    }

    private fun createDocument(
        tree: Uri, parent: Uri, name: String, mime: String, children: List<Child>,
        knownDocuments: Collection<Uri>,
    ): Uri {
        val uri = DocumentsContract.createDocument(resolver, parent, mime, name)
            ?: throw IOException("Cannot create $name in selected folder.")
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority != tree.authority) {
            throw IOException("Folder provider returned an invalid document.")
        }
        val id = DocumentsContract.getDocumentId(uri)
        if (id.isEmpty() || children.any { it.id == id } ||
            knownDocuments.any { DocumentsContract.getDocumentId(it) == id }) {
            throw IOException("Folder provider returned an existing document; refusing to overwrite it.")
        }
        return DocumentsContract.buildDocumentUriUsingTree(tree, id)
    }

    private fun availableName(name: String, used: Set<String>, directory: Boolean): String {
        if (name !in used) return name
        val dot = if (!directory) name.lastIndexOf('.').takeIf { it > 0 } else null
        val stem = dot?.let { name.substring(0, it) } ?: name
        val extension = dot?.let { name.substring(it) }.orEmpty()
        for (index in 1..10_000) {
            val candidate = "$stem ($index)$extension"
            if (candidate !in used) return candidate
        }
        throw IOException("Too many existing files named $name.")
    }

    private fun mimeType(name: String): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase(Locale.ROOT))
            ?: "application/octet-stream"

    private fun delete(entry: Entry, media: Boolean): Boolean {
        val uri = Uri.parse(entry.uri)
        return try {
            val removed = if (media) resolver.delete(uri, null, null) > 0
            else DocumentsContract.deleteDocument(resolver, uri)
            removed || resolver.query(uri, null, null, null, null)?.use { !it.moveToFirst() } == true
        } catch (_: FileNotFoundException) {
            true
        }
    }

    private fun rollback(journal: Journal, file: AtomicFile) {
        if (journal.tree != null && journal.entries.isNotEmpty() &&
            resolver.persistedUriPermissions.none {
                it.uri == Uri.parse(journal.tree) && it.isReadPermission && it.isWritePermission
            }) {
            throw IOException("Access to the previous folder was lost. Restore that access to clean up partial copies before retrying.")
        }
        var blocked = false
        for (entry in journal.entries.toList().asReversed()) {
            val removed = runCatching { delete(entry, journal.tree == null) }.getOrDefault(false)
            if (removed) {
                journal.entries.remove(entry)
                writeJournal(file, journal)
            } else blocked = true
        }
        if (blocked) throw IOException("A previous partial copy could not be removed. Restore access to the original folder to retry.")
    }

    private fun journalFile(id: String): AtomicFile {
        val key = MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).joinToString("") { "%02x".format(it) }
        return AtomicFile(File(journalDirectory, "$key.json"))
    }

    private fun readJournal(file: AtomicFile): Journal? {
        val data = try { file.openRead().use { it.readBytes() } } catch (_: FileNotFoundException) { return null }
        try {
            val json = JSONObject(data.toString(Charsets.UTF_8))
            val entries = json.getJSONArray("entries")
            return Journal(
                tree = if (json.isNull("tree")) null else json.getString("tree"),
                entries = MutableList(entries.length()) {
                    val entry = entries.getJSONObject(it)
                    Entry(entry.getString("uri"), entry.getString("label"))
                },
                complete = json.getBoolean("complete"),
                location = json.getString("location"),
            )
        } catch (error: Exception) {
            throw IOException("The export record could not be recovered; source files are kept.", error)
        }
    }

    private fun writeJournal(file: AtomicFile, journal: Journal) {
        if (!journalDirectory.isDirectory && !journalDirectory.mkdirs()) throw IOException("Cannot create export record.")
        val json = JSONObject().apply {
            put("tree", journal.tree ?: JSONObject.NULL)
            put("entries", JSONArray().apply {
                journal.entries.forEach { entry ->
                    put(JSONObject().apply { put("uri", entry.uri); put("label", entry.label) })
                }
            })
            put("complete", journal.complete)
            put("location", journal.location)
        }
        val stream = file.startWrite()
        try {
            stream.write(json.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
    }
}
