package com.novamobile.app.files

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class FileStorageManager(private val context: Context) {

    fun getGeneratedDir(): File {
        val dir = context.getExternalFilesDir("generated") ?: File(context.filesDir, "generated")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    /**
     * Saves UTF-8 content into app-accessible storage (for reliable FileProvider Open/Share)
     * AND copies it into public Download/NovaMobile/ on Android 10+ (API 29+) with zero permissions.
     */
    fun saveGeneratedFile(rawFileName: String, content: String): GeneratedFile {
        return saveBinaryFile(rawFileName, content.toByteArray(StandardCharsets.UTF_8))
    }

    fun saveBinaryFile(rawFileName: String, bytes: ByteArray): GeneratedFile {
        val safeName = GeneratedFileParser.sanitizeFileName(rawFileName)
        val localDir = getGeneratedDir()
        val localFile = uniqueLocalFile(localDir, safeName)
        localFile.writeBytes(bytes)

        var displayLocation = "App Files/generated"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
                    put(MediaStore.MediaColumns.MIME_TYPE, GeneratedFileParser.mediaStoreMimeTypeForFile(safeName))
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/NovaMobile")
                }
                val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(bytes)
                        out.flush()
                    }
                    displayLocation = "Downloads/NovaMobile"
                }
            } catch (_: Exception) {
                // Local copy inside App Files/generated remains valid for Open/Share/Save As
            }
        }

        return GeneratedFile(
            name = safeName,
            localPath = localFile.absolutePath,
            mimeType = GeneratedFileParser.mimeTypeForFile(safeName),
            displayLocation = displayLocation,
            sizeBytes = bytes.size.toLong()
        )
    }

    fun readFileText(file: GeneratedFile): String? {
        return try {
            val f = File(file.localPath)
            if (f.exists()) f.readText(StandardCharsets.UTF_8) else null
        } catch (_: Exception) {
            null
        }
    }

    fun readFileBytes(file: GeneratedFile): ByteArray? {
        return try {
            val f = File(file.localPath)
            if (f.exists()) f.readBytes() else null
        } catch (_: Exception) {
            null
        }
    }

    fun writeTextToUri(uri: Uri, content: String): Result<Unit> {
        return writeBytesToUri(uri, content.toByteArray(StandardCharsets.UTF_8))
    }

    fun writeBytesToUri(uri: Uri, bytes: ByteArray): Result<Unit> {
        return try {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(bytes)
                out.flush()
            } ?: return Result.failure(IllegalStateException("Could not open destination stream."))
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun createTimestampedExportName(): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
        return "nova_chat_export_$stamp.txt"
    }

    fun openFile(file: GeneratedFile) {
        val f = File(file.localPath)
        if (!f.exists()) {
            Toast.makeText(context, "File not found on storage.", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, file.mimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(Intent.createChooser(intent, "Open ${file.name}"))
        } catch (e: Exception) {
            Toast.makeText(context, "No viewer app found for ${file.name}", Toast.LENGTH_SHORT).show()
        }
    }

    fun shareFile(file: GeneratedFile) {
        val f = File(file.localPath)
        if (!f.exists()) {
            Toast.makeText(context, "File not found on storage.", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = file.mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, file.name)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(
                Intent.createChooser(intent, "Share ${file.name}").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: Exception) {
            Toast.makeText(context, "Could not share file: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun uniqueLocalFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val stem = name.substringBeforeLast('.')
        val ext = name.substringAfterLast('.', "txt")
        var i = 2
        while (candidate.exists()) {
            candidate = File(dir, "${stem}_$i.$ext")
            i++
        }
        return candidate
    }
}
