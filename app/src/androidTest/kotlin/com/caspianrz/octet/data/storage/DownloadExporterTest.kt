package com.caspianrz.octet.data.storage

import android.net.Uri
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class DownloadExporterTest {
    @Test fun interruptedBackgroundSaveRollsBackAndCanBeRetried() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val token = UUID.randomUUID().toString()
        val root = File(context.cacheDir, "export-suspension-$token").apply { mkdirs() }
        val file = File(root, "suspended-$token.bin").apply { writeBytes(ByteArray(20000) { 7 }) }
        var allowedChecks = 0
        var uri: Uri? = null
        try {
            val exporter = DownloadExporter(context)
            try {
                exporter.export(token, root, listOf(file.name)) {
                    // True before the journal and the provider entry; revoke
                    // partway through app-owned copy, after the entry exists.
                    ++allowedChecks <= 3
                }
                fail("Expected the interrupted save to be suspended")
            } catch (_: ExportSuspendedException) { }
            assertNull(exporter.completed(token))
            assertEquals(20000L, file.length())
            val result = exporter.export(token, root, listOf(file.name))
            val exportedUri = Uri.parse(result.uris.single())
            uri = exportedUri
            assertEquals(20000, context.contentResolver.openInputStream(exportedUri)!!.use { it.readBytes().size })
            assertEquals(result, exporter.completed(token))
        } finally {
            uri?.let { context.contentResolver.delete(it, null, null) }
            root.deleteRecursively()
        }
    }

    @Test fun publishesNestedFilesWithoutOverwritingAndRecoversCompletedResult() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val token = UUID.randomUUID().toString()
        val root = File(context.cacheDir, "export-test-$token")
        val prefix = "export-test-$token/sub"
        val relative = "$prefix/test.txt"
        val file = File(root, relative)
        file.parentFile?.mkdirs()
        file.writeText("first")
        val uris = mutableListOf<Uri>()
        try {
            val first = DownloadExporter(context).export("$token-1", root, listOf(relative))
            val firstUri = Uri.parse(first.uris.single()).also(uris::add)
            assertEquals(first, DownloadExporter(context).completed("$token-1"))
            assertEquals(first, DownloadExporter(context).export("$token-1", root, listOf(relative)))
            context.contentResolver.query(firstUri, arrayOf(
                MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.IS_PENDING,
            ), null, null, null)?.use {
                assertTrue(it.moveToFirst())
                assertEquals("Download/Octet/$prefix/", it.getString(0))
                assertEquals(0, it.getInt(1))
            } ?: error("No exported media row")
            file.writeText("second")
            val second = DownloadExporter(context).export("$token-2", root, listOf(relative))
            val secondUri = Uri.parse(second.uris.single()).also(uris::add)
            assertNotEquals(firstUri, secondUri)
            assertEquals("first", context.contentResolver.openInputStream(firstUri)!!.bufferedReader().use { it.readText() })
            assertEquals("second", context.contentResolver.openInputStream(secondUri)!!.bufferedReader().use { it.readText() })
            assertEquals("second", file.readText()) // private staging is preserved
        } finally {
            uris.forEach { context.contentResolver.delete(it, null, null) }
            root.deleteRecursively()
        }
    }
}
