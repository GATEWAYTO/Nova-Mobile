package com.novamobile.app.voice

import android.content.Context
import com.novamobile.app.data.PrefsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

enum class SherpaVoiceArchitecture { VITS_PIPER, KOKORO }

enum class SherpaVoicePackOption(
    val displayName: String,
    val folderName: String,
    val architecture: SherpaVoiceArchitecture,
    val primaryUrl: String,
    val fallbackUrl: String?,
    val approxSizeMb: Int,
    val minRamHint: String,
    val defaultSpeakerId: Int = 0
) {
    HINDI_PRATHAM(
        displayName = "Hindi Male — Pratham (Piper VITS • ~64 MB • 2 GB RAM Safe)",
        folderName = "vits-piper-hi_IN-pratham-medium",
        architecture = SherpaVoiceArchitecture.VITS_PIPER,
        primaryUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-hi_IN-pratham-medium.tar.bz2",
        fallbackUrl = "https://huggingface.co/4-alokk/piper-voices/resolve/main/vits-piper-hi_IN-pratham-medium.tar.bz2",
        approxSizeMb = 64,
        minRamHint = "2 GB+ RAM"
    ),
    HINDI_PRIYAMVADA(
        displayName = "Hindi Female — Priyamvada (Piper VITS • ~64 MB • 2 GB RAM Safe)",
        folderName = "vits-piper-hi_IN-priyamvada-medium",
        architecture = SherpaVoiceArchitecture.VITS_PIPER,
        primaryUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-hi_IN-priyamvada-medium.tar.bz2",
        fallbackUrl = "https://huggingface.co/4-alokk/piper-voices/resolve/main/vits-piper-hi_IN-priyamvada-medium.tar.bz2",
        approxSizeMb = 64,
        minRamHint = "2 GB+ RAM"
    ),
    HINDI_ROHAN(
        displayName = "Hindi Male — Rohan (Piper VITS • ~64 MB • 2 GB RAM Safe)",
        folderName = "vits-piper-hi_IN-rohan-medium",
        architecture = SherpaVoiceArchitecture.VITS_PIPER,
        primaryUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-hi_IN-rohan-medium.tar.bz2",
        fallbackUrl = "https://huggingface.co/4-alokk/piper-voices/resolve/main/vits-piper-hi_IN-rohan-medium.tar.bz2",
        approxSizeMb = 64,
        minRamHint = "2 GB+ RAM"
    ),
    ENGLISH_LESSAC(
        displayName = "English — Lessac (Piper VITS • ~64 MB • 2 GB RAM Safe)",
        folderName = "vits-piper-en_US-lessac-medium",
        architecture = SherpaVoiceArchitecture.VITS_PIPER,
        primaryUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-en_US-lessac-medium.tar.bz2",
        fallbackUrl = "https://huggingface.co/4-alokk/piper-voices/resolve/main/vits-piper-en_US-lessac-medium.tar.bz2",
        approxSizeMb = 64,
        minRamHint = "2 GB+ RAM"
    ),
    KOKORO_MULTI_INT8(
        displayName = "Kokoro-82M Multi-Lang int8 (~140 MB • Best on 4–12 GB RAM)",
        folderName = "kokoro-int8-multi-lang-v1_1",
        architecture = SherpaVoiceArchitecture.KOKORO,
        primaryUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-int8-multi-lang-v1_1.tar.bz2",
        fallbackUrl = null,
        approxSizeMb = 140,
        minRamHint = "4 GB+ RAM",
        defaultSpeakerId = 0
    );

    companion object {
        fun fromId(id: String?): SherpaVoicePackOption =
            values().firstOrNull { it.name == id } ?: HINDI_PRATHAM
    }
}

class SherpaVoicePackManager(private val context: Context) {

    private val prefs = PrefsManager(context)
    private val client = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    fun getVoicePacksRoot(): File {
        val base = context.getExternalFilesDir("tts_models") ?: File(context.filesDir, "tts_models")
        if (!base.exists()) base.mkdirs()
        return base
    }

    fun getSelectedPack(): SherpaVoicePackOption =
        SherpaVoicePackOption.fromId(prefs.selectedSherpaVoicePackId)

    fun findInstalledPackDir(option: SherpaVoicePackOption = getSelectedPack()): File? {
        val candidate = File(getVoicePacksRoot(), option.folderName)
        if (isValidPackDir(candidate, option.architecture)) return candidate
        candidate.listFiles()?.firstOrNull { it.isDirectory && isValidPackDir(it, option.architecture) }?.let { return it }
        return null
    }

    fun findAnyInstalledPack(): Pair<SherpaVoicePackOption, File>? {
        val preferred = getSelectedPack()
        findInstalledPackDir(preferred)?.let { return preferred to it }
        for (opt in SherpaVoicePackOption.values()) {
            findInstalledPackDir(opt)?.let { return opt to it }
        }
        return null
    }

    fun isValidPackDir(dir: File, arch: SherpaVoiceArchitecture): Boolean {
        if (!dir.exists() || !dir.isDirectory) return false
        val hasOnnx = dir.listFiles()?.any { it.isFile && it.name.endsWith(".onnx") } == true
        val hasTokens = File(dir, "tokens.txt").exists()
        if (!hasOnnx || !hasTokens) return false
        return if (arch == SherpaVoiceArchitecture.KOKORO) {
            File(dir, "voices.bin").exists()
        } else {
            true
        }
    }

    fun deletePack(option: SherpaVoicePackOption): Boolean {
        val target = File(getVoicePacksRoot(), option.folderName)
        return if (target.exists()) target.deleteRecursively() else false
    }

    suspend fun downloadAndInstallPack(
        option: SherpaVoicePackOption,
        onProgress: (percent: Int, status: String) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        findInstalledPackDir(option)?.let { existing ->
            prefs.selectedSherpaVoicePackId = option.name
            onProgress(100, "Already installed: ${option.folderName}")
            return@withContext Result.success(existing)
        }

        val archiveFile = File(getVoicePacksRoot(), "${option.folderName}.tar.bz2.part")
        val urls = listOfNotNull(option.primaryUrl, option.fallbackUrl)
        var lastError: Exception? = null

        for ((idx, url) in urls.withIndex()) {
            try {
                if (archiveFile.exists()) archiveFile.delete()
                val sourceTag = if (idx == 0) "GitHub" else "Mirror"
                onProgress(2, "Connecting to $sourceTag (${option.approxSizeMb} MB)...")

                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "NovaMobile/2.1 (Android)")
                    .build()

                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                    val body = resp.body ?: throw IllegalStateException("Empty download body")
                    val total = body.contentLength()
                    var downloaded = 0L
                    var lastPct = -1

                    FileOutputStream(archiveFile).use { fos ->
                        body.byteStream().use { ins ->
                            val buf = ByteArray(16 * 1024)
                            while (true) {
                                val n = ins.read(buf)
                                if (n == -1) break
                                fos.write(buf, 0, n)
                                downloaded += n
                                if (total > 0) {
                                    val pct = ((downloaded * 75L) / total).toInt().coerceIn(2, 75)
                                    if (pct != lastPct) {
                                        lastPct = pct
                                        val mb = downloaded / (1024.0 * 1024.0)
                                        val totMb = total / (1024.0 * 1024.0)
                                        onProgress(pct, String.format("Downloading %.1f / %.1f MB...", mb, totMb))
                                    }
                                }
                            }
                        }
                    }
                }

                onProgress(78, "Extracting offline neural voice pack...")
                val destRoot = getVoicePacksRoot()
                extractTarBz2(archiveFile, destRoot)
                archiveFile.delete()

                val installed = findInstalledPackDir(option)
                    ?: throw IllegalStateException("Archive extracted but .onnx / tokens.txt not found.")
                prefs.selectedSherpaVoicePackId = option.name
                onProgress(100, "Installed offline voice: ${option.folderName}")
                return@withContext Result.success(installed)
            } catch (e: Exception) {
                lastError = e
                try { archiveFile.delete() } catch (_: Exception) {}
            }
        }
        Result.failure(lastError ?: IllegalStateException("Voice pack download failed"))
    }

    private fun extractTarBz2(archive: File, destRoot: File) {
        val canonicalRoot = destRoot.canonicalPath + File.separator
        FileInputStream(archive).use { fis ->
            BufferedInputStream(fis, 32 * 1024).use { bis ->
                BZip2CompressorInputStream(bis).use { bzis ->
                    TarArchiveInputStream(bzis).use { tis ->
                        var entry = tis.nextEntry
                        val buf = ByteArray(16 * 1024)
                        while (entry != null) {
                            val cleanName = entry.name.trimStart('/')
                            val outFile = File(destRoot, cleanName)
                            if (!outFile.canonicalPath.startsWith(canonicalRoot)) {
                                entry = tis.nextEntry
                                continue
                            }
                            if (entry.isDirectory) {
                                outFile.mkdirs()
                            } else {
                                outFile.parentFile?.mkdirs()
                                FileOutputStream(outFile).use { fos ->
                                    while (true) {
                                        val n = tis.read(buf)
                                        if (n == -1) break
                                        fos.write(buf, 0, n)
                                    }
                                }
                            }
                            entry = tis.nextEntry
                        }
                    }
                }
            }
        }
    }
}
