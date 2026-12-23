package com.caspianrz.octet.data.storage

import java.io.File
import java.io.IOException

internal data class StagedFile(val relative: String, val file: File, val length: Long)

internal fun validateExportPaths(root: File, paths: List<String>): List<StagedFile> {
    val canonicalRoot = root.canonicalFile
    if (!canonicalRoot.isDirectory || paths.isEmpty()) throw IOException("No completed files to save.")
    val unique = paths.toSet()
    if (unique.size != paths.size) throw IOException("Duplicate download file paths.")
    return paths.map { relative ->
        val components = relative.split('/')
        if (components.any { it.isEmpty() || it == "." || it == ".." ||
                it.any { char -> char == '\\' || char == ':' || char.isISOControl() } } ||
            File(relative).isAbsolute) {
            throw IOException("Unsafe download path: $relative")
        }
        if (components.dropLast(1).indices.any { unique.contains(components.take(it + 1).joinToString("/")) }) {
            throw IOException("A download file also appears as a directory: $relative")
        }
        val file = File(canonicalRoot, relative)
        val canonical = file.canonicalFile
        if (canonical != file.absoluteFile || !canonical.path.startsWith(canonicalRoot.path + File.separator) ||
            !canonical.isFile) {
            throw IOException("Completed source file is missing or unsafe: $relative")
        }
        StagedFile(relative, canonical, canonical.length())
    }
}
