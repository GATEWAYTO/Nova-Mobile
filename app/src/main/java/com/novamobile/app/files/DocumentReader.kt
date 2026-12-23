package com.novamobile.app.files

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import java.io.ByteArrayOutputStream
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale

class DocumentReader(private val context: Context) {

    companion object {
        private const val MAX_TEXT_BYTES = 256 * 1024 // 256 KB RAM cap for text/code files
        private const val MAX_PDF_COPY_BYTES = 15L * 1024L * 1024L
        private const val MAX_PDF_INLINE_BYTES = 8L * 1024L * 1024L
        private const val MAX_PDF_PAGES = 25
        private const val MAX_EXTRACTED_CHARS = 20_000
        @Volatile private var pdfBoxInitialized = false
    }

    suspend fun readDocument(uri: Uri): Result<AttachedDocument> = withContext(Dispatchers.IO) {
        try {
            val resolver = context.contentResolver
            var displayName = "uploaded_file.txt"
            var reportedSize = -1L

            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0 && !c.isNull(nameIdx)) displayName = c.getString(nameIdx)
                    if (sizeIdx >= 0 && !c.isNull(sizeIdx)) reportedSize = c.getLong(sizeIdx)
                }
            }

            val mime = resolver.getType(uri).orEmpty().lowercase(Locale.ROOT)
            val ext = displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)
            val isPdf = ext == "pdf" || mime == "application/pdf"
            val isImg = mime.startsWith("image/") || ext in setOf("png", "jpg", "jpeg", "webp", "bmp")

            when {
                isImg -> readImageDocument(uri, displayName, mime, reportedSize)
                isPdf -> readPdfDocument(uri, displayName, reportedSize)
                else -> readTextLikeDocument(uri, displayName, mime, reportedSize)
            }
        } catch (e: Exception) {
            Result.failure(IllegalStateException("Could not read file: ${e.message}"))
        }
    }

    private fun readImageDocument(
        uri: Uri,
        fileName: String,
        mime: String,
        reportedSize: Long
    ): Result<AttachedDocument> {
        return try {
            val cacheDir = File(context.cacheDir, "doc_cache")
            if (!cacheDir.exists()) cacheDir.mkdirs()

            // First pass: decode bounds only so huge camera photos never OOM on 2 GB RAM
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, boundsOpts) }
            val maxDim = 1024
            var sample = 1
            while ((boundsOpts.outWidth / sample) > maxDim || (boundsOpts.outHeight / sample) > maxDim) {
                sample *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val bmp = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, decodeOpts)
            } ?: return Result.failure(IllegalStateException("Could not decode pasted/selected image."))

            val outStream = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 80, outStream)
            val jpegBytes = outStream.toByteArray()
            val width = bmp.width
            val height = bmp.height
            bmp.recycle()

            val safeName = if (fileName.contains('.')) fileName else "pasted_image_${System.currentTimeMillis() % 10000}.jpg"
            val cachedImg = File(cacheDir, "img_${System.currentTimeMillis()}.jpg")
            cachedImg.writeBytes(jpegBytes)

            val b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
            Result.success(
                AttachedDocument(
                    fileName = safeName,
                    mimeType = mime.ifBlank { "image/jpeg" },
                    sizeBytes = if (reportedSize > 0) reportedSize else jpegBytes.size.toLong(),
                    extractedText = "",
                    pageInfo = "${width}x${height}",
                    isImage = true,
                    localImagePath = cachedImg.absolutePath,
                    base64Jpeg = b64
                )
            )
        } catch (e: Exception) {
            Result.failure(IllegalStateException("Image read error: ${e.message}"))
        }
    }

    private fun readTextLikeDocument(
        uri: Uri,
        fileName: String,
        mime: String,
        reportedSize: Long
    ): Result<AttachedDocument> {
        val stream = context.contentResolver.openInputStream(uri)
            ?: return Result.failure(IllegalStateException("Unable to open selected file."))
        return stream.use { input ->
            val buf = ByteArray(MAX_TEXT_BYTES + 1)
            var total = 0
            while (total < buf.size) {
                val read = input.read(buf, total, buf.size - total)
                if (read == -1) break
                total += read
            }
            val wasTruncated = total > MAX_TEXT_BYTES
            val usableLen = if (wasTruncated) MAX_TEXT_BYTES else total
            var text = String(buf, 0, usableLen, StandardCharsets.UTF_8)
            if (text.startsWith("\uFEFF")) text = text.substring(1)

            val trimmed = if (text.length > MAX_EXTRACTED_CHARS) {
                text.substring(0, MAX_EXTRACTED_CHARS)
            } else text
            val finalTruncated = wasTruncated || text.length > MAX_EXTRACTED_CHARS

            Result.success(
                AttachedDocument(
                    fileName = fileName,
                    mimeType = mime.ifBlank { GeneratedFileParser.mimeTypeForFile(fileName) },
                    sizeBytes = if (reportedSize > 0) reportedSize else usableLen.toLong(),
                    extractedText = trimmed,
                    truncated = finalTruncated,
                    pageInfo = "${text.lines().size} lines"
                )
            )
        }
    }

    private fun readPdfDocument(
        uri: Uri,
        fileName: String,
        reportedSize: Long
    ): Result<AttachedDocument> {
        val cacheDir = File(context.cacheDir, "doc_cache")
        if (!cacheDir.exists()) cacheDir.mkdirs()
        val tempPdf = File(cacheDir, "upload_${System.currentTimeMillis()}.pdf")

        return try {
            val stream = context.contentResolver.openInputStream(uri)
                ?: return Result.failure(IllegalStateException("Unable to open PDF stream."))
            var copiedBytes = 0L
            stream.use { input ->
                FileOutputStream(tempPdf).use { fos ->
                    val chunk = ByteArray(32 * 1024)
                    while (true) {
                        val n = input.read(chunk)
                        if (n == -1) break
                        copiedBytes += n
                        if (copiedBytes > MAX_PDF_COPY_BYTES) {
                            return Result.failure(IllegalStateException("PDF exceeds 15 MB low-RAM limit."))
                        }
                        fos.write(chunk, 0, n)
                    }
                    fos.flush()
                }
            }

            if (!pdfBoxInitialized) {
                PDFBoxResourceLoader.init(context.applicationContext)
                pdfBoxInitialized = true
            }

            var extracted = ""
            var pageCount = 0
            var truncated = false
            var doc: PDDocument? = null
            try {
                doc = PDDocument.load(tempPdf)
                if (doc.isEncrypted) {
                    return Result.failure(IllegalStateException("Password-protected PDFs cannot be opened."))
                }
                pageCount = doc.numberOfPages
                if (pageCount > 0) {
                    val pagesToRead = minOf(pageCount, MAX_PDF_PAGES)
                    val stripper = PDFTextStripper().apply {
                        startPage = 1
                        endPage = pagesToRead
                        sortByPosition = true
                    }
                    extracted = stripper.getText(doc).orEmpty().trim()
                }
                if (pageCount > MAX_PDF_PAGES || extracted.length > MAX_EXTRACTED_CHARS) {
                    truncated = true
                }
                if (extracted.length > MAX_EXTRACTED_CHARS) {
                    extracted = extracted.substring(0, MAX_EXTRACTED_CHARS)
                }
            } finally {
                try { doc?.close() } catch (_: Exception) {}
            }

            val isScanned = extracted.length < 25
            val base64ForGemini = if (isScanned && tempPdf.length() <= MAX_PDF_INLINE_BYTES) {
                Base64.encodeToString(tempPdf.readBytes(), Base64.NO_WRAP)
            } else null

            val pagesLabel = if (pageCount > 0) "$pageCount pg" else "PDF"
            val finalInfo = if (isScanned) "$pagesLabel • scanned" else pagesLabel

            Result.success(
                AttachedDocument(
                    fileName = fileName,
                    mimeType = "application/pdf",
                    sizeBytes = if (reportedSize > 0) reportedSize else tempPdf.length(),
                    extractedText = extracted,
                    truncated = truncated,
                    pageInfo = finalInfo,
                    isScannedPdf = isScanned,
                    base64Pdf = base64ForGemini
                )
            )
        } catch (e: Exception) {
            Result.failure(IllegalStateException("PDF read error: ${e.message}"))
        } finally {
            try { if (tempPdf.exists()) tempPdf.delete() } catch (_: Exception) {}
        }
    }
}
