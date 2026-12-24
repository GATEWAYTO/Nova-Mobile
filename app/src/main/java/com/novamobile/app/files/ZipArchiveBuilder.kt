package com.novamobile.app.files

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Pure-Kotlin ZIP archive builder using java.util.zip.ZipOutputStream.
 * Packs multiple generated files (e.g., index.html, style.css, script.js) into one clean .zip.
 */
object ZipArchiveBuilder {

    fun createZipBytes(files: List<PendingGeneratedFile>): ByteArray {
        val baos = ByteArrayOutputStream()
        val usedEntries = HashSet<String>()
        ZipOutputStream(baos).use { zos ->
            for (file in files) {
                val safeName = ensureUniqueEntry(
                    GeneratedFileParser.sanitizeFileName(file.fileName),
                    usedEntries
                )
                usedEntries.add(safeName)
                val entry = ZipEntry(safeName)
                zos.putNextEntry(entry)
                zos.write(file.content.toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()
            }
            zos.finish()
        }
        return baos.toByteArray()
    }

    private fun ensureUniqueEntry(name: String, used: Set<String>): String {
        if (name !in used) return name
        val stem = name.substringBeforeLast('.')
        val ext = name.substringAfterLast('.', "txt")
        var n = 2
        while ("${stem}_$n.$ext" in used) n++
        return "${stem}_$n.$ext"
    }
}
