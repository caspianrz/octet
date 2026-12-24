package com.caspianrz.octet.data.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files

class ExportPathsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun preservesNestedPathsAndEmptyFiles() {
        val root = folder.newFolder("staged")
        File(root, "torrent/sub").mkdirs()
        File(root, "torrent/sub/video.mkv").writeText("test")
        File(root, "torrent/empty").createNewFile()
        val files = validateExportPaths(root, listOf("torrent/sub/video.mkv", "torrent/empty"))
        assertEquals(listOf("torrent/sub/video.mkv", "torrent/empty"), files.map { it.relative })
        assertEquals(listOf(4L, 0L), files.map { it.length })
    }

    @Test fun rejectsTraversalAbsoluteDuplicateAndMissingPaths() {
        val root = folder.newFolder("staged")
        val outside = folder.newFile("outside")
        File(root, "good").createNewFile()
        for (paths in listOf(
            listOf("../outside"),
            listOf(outside.absolutePath),
            listOf("x/../good"),
            listOf("x//good"),
            listOf("x\\good"),
            listOf("good", "good"),
            listOf("missing"),
            listOf(""),
            emptyList(),
        )) {
            assertThrows(IOException::class.java) { validateExportPaths(root, paths) }
        }
    }

    @Test fun refusesSymlinkToAnOutsideFile() {
        val root = folder.newFolder("staged")
        val outside = folder.newFile("outside")
        try {
            Files.createSymbolicLink(File(root, "alias").toPath(), outside.toPath())
        } catch (error: IOException) {
            // Windows without developer mode may not permit creating symlinks.
            assumeNoException(error)
        } catch (error: UnsupportedOperationException) {
            assumeNoException(error)
        }
        assertThrows(IOException::class.java) { validateExportPaths(root, listOf("alias")) }
    }
}
