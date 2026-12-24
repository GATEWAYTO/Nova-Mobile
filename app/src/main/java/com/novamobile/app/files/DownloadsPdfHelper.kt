package com.novamobile.app.files

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File

data class DownloadedPdfEntry(
    val name: String,
    val uri: Uri,
    val sizeBytes: Long,
    val lastModifiedMs: Long
)

/**
 * Finds and opens the most recently downloaded PDF in the device's Downloads folder,
 * just like tapping it inside File Manager.
 */
object DownloadsPdfHelper {

    fun findLatestDownloadedPdf(context: Context): DownloadedPdfEntry? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val projection = arrayOf(
                    MediaStore.Downloads._ID,
                    MediaStore.Downloads.DISPLAY_NAME,
                    MediaStore.Downloads.SIZE,
                    MediaStore.Downloads.DATE_MODIFIED
                )
                val selection = "${MediaStore.Downloads.MIME_TYPE}=? OR ${MediaStore.Downloads.DISPLAY_NAME} LIKE ?"
                val selectionArgs = arrayOf("application/pdf", "%.pdf")
                val sortOrder = "${MediaStore.Downloads.DATE_MODIFIED} DESC"
                context.contentResolver.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    projection, selection, selectionArgs, sortOrder
                )?.use { c ->
                    if (c.moveToFirst()) {
                        val id = c.getLong(0)
                        val name = c.getString(1) ?: "document.pdf"
                        val size = c.getLong(2)
                        val modMs = c.getLong(3) * 1000L
                        val uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id)
                        return DownloadedPdfEntry(name, uri, size, modMs)
                    }
                }
            } catch (_: Exception) {}
        }

        val candidates = mutableListOf<File>()
        @Suppress("DEPRECATION")
        val pubDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (pubDir != null && pubDir.exists()) {
            pubDir.listFiles()?.filter { it.isFile && it.name.endsWith(".pdf", true) }?.let { candidates.addAll(it) }
            File(pubDir, "NovaMobile").listFiles()?.filter { it.isFile && it.name.endsWith(".pdf", true) }?.let { candidates.addAll(it) }
        }
        context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".pdf", true) }?.let { candidates.addAll(it) }

        val newest = candidates.maxByOrNull { it.lastModified() } ?: return null
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", newest)
        return DownloadedPdfEntry(newest.name, uri, newest.length(), newest.lastModified())
    }

    fun openPdfInViewer(context: Context, entry: DownloadedPdfEntry): Boolean {
        return try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(entry.uri, "application/pdf")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "Open ${entry.name}").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: Exception) {
            false
        }
    }
}
