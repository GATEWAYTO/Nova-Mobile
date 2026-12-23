package com.novamobile.app.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit

enum class LocalAiModelOption(
    val displayName: String,
    val fileName: String,
    val downloadUrl: String,
    val approxSizeMb: Int,
    val minRamGb: Int
) {
    QWEN_0_5B(
        displayName = "Qwen2.5 0.5B Instruct (~386 MB • 2 GB RAM)",
        fileName = "Qwen2.5-0.5B-Instruct-Q4_K_M.gguf",
        downloadUrl = "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf",
        approxSizeMb = 386,
        minRamGb = 2
    ),
    QWEN_1_5B(
        displayName = "Qwen2.5 1.5B Instruct (~1.0 GB • 4 GB RAM)",
        fileName = "Qwen2.5-1.5B-Instruct-Q4_K_M.gguf",
        downloadUrl = "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_k_m.gguf",
        approxSizeMb = 1020,
        minRamGb = 4
    ),
    QWEN_3B(
        displayName = "Qwen2.5 3B Instruct (~2.0 GB • 6-8 GB RAM)",
        fileName = "Qwen2.5-3B-Instruct-Q4_K_M.gguf",
        downloadUrl = "https://huggingface.co/Qwen/Qwen2.5-3B-Instruct-GGUF/resolve/main/qwen2.5-3b-instruct-q4_k_m.gguf",
        approxSizeMb = 2050,
        minRamGb = 6
    ),
    QWEN_7B(
        displayName = "Qwen2.5 7B Instruct (~4.7 GB • 12 GB+ RAM)",
        fileName = "Qwen2.5-7B-Instruct-Q4_K_M.gguf",
        downloadUrl = "https://huggingface.co/bartowski/Qwen2.5-7B-Instruct-GGUF/resolve/main/Qwen2.5-7B-Instruct-Q4_K_M.gguf",
        approxSizeMb = 4680,
        minRamGb = 12
    )
}

class ModelDownloadManager(private val context: Context) {

    companion object {
        const val DEFAULT_GGUF_FILENAME = "Qwen2.5-0.5B-Instruct-Q4_K_M.gguf"
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun getModelsDir(): File {
        val dir = context.getExternalFilesDir("models") ?: File(context.filesDir, "models")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun getModelFile(option: LocalAiModelOption): File = File(getModelsDir(), option.fileName)

    fun getDefaultModelFile(): File = getModelFile(LocalAiModelOption.QWEN_0_5B)

    fun getActiveModelFile(): File {
        val saved = PrefsManager(context).installedGgufPath
        if (!saved.isNullOrBlank()) {
            val f = File(saved)
            if (f.exists() && hasGgufMagicHeader(f)) return f
        }
        return getDefaultModelFile()
    }

    fun isModelInstalled(option: LocalAiModelOption): Boolean {
        val f = getModelFile(option)
        return f.exists() && f.length() > 100L * 1024L * 1024L && hasGgufMagicHeader(f)
    }

    fun isDefaultModelInstalled(): Boolean {
        val active = getActiveModelFile()
        return active.exists() && active.length() > 100L * 1024L * 1024L && hasGgufMagicHeader(active)
    }

    fun hasGgufMagicHeader(file: File): Boolean {
        if (!file.exists() || file.length() < 4) return false
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val header = ByteArray(4)
                raf.readFully(header)
                header[0] == 'G'.code.toByte() &&
                    header[1] == 'G'.code.toByte() &&
                    header[2] == 'U'.code.toByte() &&
                    header[3] == 'F'.code.toByte()
            }
        } catch (_: Exception) {
            false
        }
    }

    suspend fun downloadModel(
        option: LocalAiModelOption,
        onProgress: (percent: Int, downloadedMb: Float, totalMb: Float) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        val targetFile = getModelFile(option)
        val partFile = File(getModelsDir(), "${option.fileName}.part")
        try {
            val existingBytes = if (partFile.exists()) partFile.length() else 0L
            val reqBuilder = Request.Builder()
                .url(option.downloadUrl)
                .header("User-Agent", "NovaMobile/1.0 (Android)")
            if (existingBytes > 0L) reqBuilder.header("Range", "bytes=$existingBytes-")

            client.newCall(reqBuilder.build()).execute().use { response ->
                if (!response.isSuccessful && response.code != 206) {
                    return@withContext Result.failure(IllegalStateException("HTTP ${response.code}"))
                }
                val isResumed = response.code == 206
                val startOffset = if (isResumed) existingBytes else 0L
                val body = response.body ?: return@withContext Result.failure(IllegalStateException("Empty body"))
                val totalBytes = if (body.contentLength() > 0) {
                    startOffset + body.contentLength()
                } else {
                    option.approxSizeMb.toLong() * 1024L * 1024L
                }

                FileOutputStream(partFile, isResumed).use { fos ->
                    val buffer = ByteArray(64 * 1024)
                    var downloaded = startOffset
                    val input = body.byteStream()
                    var lastEmit = 0L
                    while (isActive) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        fos.write(buffer, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastEmit >= 200L) {
                            lastEmit = now
                            val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                            onProgress(pct, downloaded / (1024f * 1024f), totalBytes / (1024f * 1024f))
                        }
                    }
                    if (!isActive) return@withContext Result.failure(IllegalStateException("Download cancelled"))
                    fos.flush()
                }

                if (!hasGgufMagicHeader(partFile)) {
                    partFile.delete()
                    return@withContext Result.failure(IllegalStateException("Downloaded file failed GGUF header verification"))
                }
                if (targetFile.exists()) targetFile.delete()
                if (!partFile.renameTo(targetFile)) {
                    return@withContext Result.failure(IllegalStateException("Could not finalize .part file"))
                }
                val finalMb = targetFile.length() / (1024f * 1024f)
                onProgress(100, finalMb, finalMb)
                val prefs = PrefsManager(context)
                prefs.installedGgufPath = targetFile.absolutePath
                prefs.selectedLocalModelId = option.name
                Result.success(targetFile)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
