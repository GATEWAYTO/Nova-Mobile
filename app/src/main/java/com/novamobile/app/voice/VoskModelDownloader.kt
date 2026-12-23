package com.novamobile.app.voice

import android.content.Context
import com.novamobile.app.data.PrefsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

enum class VoskModelOption(
    val displayName: String,
    val folderName: String,
    val downloadUrl: String,
    val approxSizeMb: Int
) {
    INDIAN_ENGLISH(
        displayName = "Indian English",
        folderName = "vosk-model-small-en-in-0.4",
        downloadUrl = "https://alphacephei.com/vosk/models/vosk-model-small-en-in-0.4.zip",
        approxSizeMb = 36
    ),
    HINDI(
        displayName = "Hindi",
        folderName = "vosk-model-small-hi-0.22",
        downloadUrl = "https://alphacephei.com/vosk/models/vosk-model-small-hi-0.22.zip",
        approxSizeMb = 42
    ),
    US_ENGLISH(
        displayName = "US English",
        folderName = "vosk-model-small-en-us-0.15",
        downloadUrl = "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip",
        approxSizeMb = 40
    )
}

class VoskModelDownloader(private val context: Context) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun getVoskRootDir(): File {
        val dir = context.getExternalFilesDir("vosk") ?: File(context.filesDir, "vosk")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun findInstalledModelDir(): File? {
        val saved = PrefsManager(context).installedVoskModelDir
        if (!saved.isNullOrBlank()) {
            val f = File(saved)
            if (isValidVoskModelDir(f)) return f
        }
        val children = getVoskRootDir().listFiles() ?: return null
        return children.firstOrNull { it.isDirectory && isValidVoskModelDir(it) }
    }

    private fun isValidVoskModelDir(dir: File): Boolean {
        if (!dir.exists() || !dir.isDirectory) return false
        return File(dir, "am").exists() || File(dir, "conf").exists()
    }

    suspend fun downloadAndExtract(
        option: VoskModelOption,
        onStatus: (percent: Int, message: String) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        val root = getVoskRootDir()
        val partZip = File(root, "${option.folderName}.zip.part")
        val finalZip = File(root, "${option.folderName}.zip")
        val targetDir = File(root, option.folderName)

        try {
            onStatus(0, "Downloading ${option.displayName} (~${option.approxSizeMb} MB)...")
            val req = Request.Builder()
                .url(option.downloadUrl)
                .header("User-Agent", "NovaMobile/1.0 (Android)")
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IllegalStateException("HTTP ${resp.code}"))
                }
                val body = resp.body ?: return@withContext Result.failure(IllegalStateException("Empty body"))
                val total = if (body.contentLength() > 0) body.contentLength() else option.approxSizeMb * 1024L * 1024L

                FileOutputStream(partZip).use { fos ->
                    val buf = ByteArray(32 * 1024)
                    var readTotal = 0L
                    val input = body.byteStream()
                    var lastEmit = 0L
                    while (isActive) {
                        val n = input.read(buf)
                        if (n == -1) break
                        fos.write(buf, 0, n)
                        readTotal += n
                        val now = System.currentTimeMillis()
                        if (now - lastEmit >= 200L) {
                            lastEmit = now
                            val pct = ((readTotal * 85L) / total).toInt().coerceIn(0, 85)
                            onStatus(pct, "Downloading ${option.displayName}: ${readTotal / (1024 * 1024)} MB")
                        }
                    }
                    if (!isActive) return@withContext Result.failure(IllegalStateException("Cancelled"))
                    fos.flush()
                }
            }

            if (finalZip.exists()) finalZip.delete()
            partZip.renameTo(finalZip)

            onStatus(88, "Extracting offline voice model...")
            if (targetDir.exists()) targetDir.deleteRecursively()
            extractZipSafely(finalZip, root)
            finalZip.delete()

            val extracted = if (isValidVoskModelDir(targetDir)) {
                targetDir
            } else {
                root.listFiles()?.firstOrNull { it.isDirectory && isValidVoskModelDir(it) }
                    ?: return@withContext Result.failure(IllegalStateException("Extracted Vosk model directory invalid"))
            }

            PrefsManager(context).installedVoskModelDir = extracted.absolutePath
            onStatus(100, "Installed: ${extracted.name}")
            Result.success(extracted)
        } catch (e: Exception) {
            partZip.delete()
            finalZip.delete()
            Result.failure(e)
        }
    }

    private fun extractZipSafely(zipFile: File, destDir: File) {
        val canonicalDest = destDir.canonicalPath + File.separator
        ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
            var entry = zis.nextEntry
            val buffer = ByteArray(16 * 1024)
            while (entry != null) {
                val outFile = File(destDir, entry.name)
                if (!outFile.canonicalPath.startsWith(canonicalDest)) {
                    throw SecurityException("Blocked zip path traversal: ${entry.name}")
                }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { fos ->
                        var n = zis.read(buffer)
                        while (n != -1) {
                            fos.write(buffer, 0, n)
                            n = zis.read(buffer)
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }
}
