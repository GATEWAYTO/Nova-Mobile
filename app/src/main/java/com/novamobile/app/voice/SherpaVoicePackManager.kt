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
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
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
    HINDI_ROHAN(
        displayName = "Hindi Male — Rohan (Piper VITS • ~64 MB • 2 GB RAM Safe)",
        folderName = "vits-piper-hi_IN-rohan-medium",
        architecture = SherpaVoiceArchitecture.VITS_PIPER,
        primaryUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-hi_IN-rohan-medium.tar.bz2",
        fallbackUrl = "https://huggingface.co/4-alokk/piper-voices/resolve/main/vits-piper-hi_IN-rohan-medium.tar.bz2",
        approxSizeMb = 64,
        minRamHint = "2 GB+ RAM"
    ),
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
            values().firstOrNull { it.name == id } ?: HINDI_ROHAN
    }
}

class SherpaVoicePackManager(private val context: Context) {

    companion object {
        private const val COMPLETE_MARKER = ".nova_voice_ok"
    }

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

    /**
     * Strictly verifies that the voice pack finished full atomic extraction:
     * - Non-empty .onnx file
     * - tokens.txt
     * - espeak-ng-data/phontab (critical for Piper VITS & Kokoro phonemizer — prevents silent OfflineTts crash)
     * - voices.bin (for Kokoro)
     */
    fun isValidPackDir(dir: File, arch: SherpaVoiceArchitecture): Boolean {
        if (!dir.exists() || !dir.isDirectory) return false
        val onnx = dir.listFiles()?.firstOrNull { it.isFile && it.name.endsWith(".onnx") && it.length() > 1_000_000L }
            ?: return false
        if (!File(dir, "tokens.txt").let { it.exists() && it.length() > 10L }) return false

        val espeakDir = File(dir, "espeak-ng-data")
        val hasPhontab = File(espeakDir, "phontab").let { it.exists() && it.length() > 100L }
        if (!hasPhontab) return false

        if (arch == SherpaVoiceArchitecture.KOKORO) {
            if (!File(dir, "voices.bin").let { it.exists() && it.length() > 1000L }) return false
        }
        return onnx.exists()
    }

    fun deletePack(option: SherpaVoicePackOption): Boolean {
        val target = File(getVoicePacksRoot(), option.folderName)
        val staging = File(getVoicePacksRoot(), "${option.folderName}.tmp")
        if (staging.exists()) staging.deleteRecursively()
        return if (target.exists()) target.deleteRecursively() else false
    }

    suspend fun downloadAndInstallPack(
        option: SherpaVoicePackOption,
        onProgress: (percent: Int, status: String) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        findInstalledPackDir(option)?.let { existing ->
            prefs.selectedSherpaVoicePackId = option.name
            onProgress(100, "Installed & verified: ${option.folderName}")
            return@withContext Result.success(existing)
        }

        // Clean any incomplete/corrupt previous extraction before downloading fresh
        val finalDir = File(getVoicePacksRoot(), option.folderName)
        if (finalDir.exists() && !isValidPackDir(finalDir, option.architecture)) {
            finalDir.deleteRecursively()
        }

        val archiveFile = File(getVoicePacksRoot(), "${option.folderName}.tar.bz2.part")
        val stagingRoot = File(getVoicePacksRoot(), "${option.folderName}.tmp")
        val urls = listOfNotNull(option.primaryUrl, option.fallbackUrl)
        var lastError: Exception? = null

        for ((idx, url) in urls.withIndex()) {
            try {
                if (archiveFile.exists()) archiveFile.delete()
                if (stagingRoot.exists()) stagingRoot.deleteRecursively()
                stagingRoot.mkdirs()

                val sourceTag = if (idx == 0) "GitHub" else "Mirror"
                onProgress(2, "Connecting to $sourceTag (${option.approxSizeMb} MB)...")

                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "NovaMobile/2.2 (Android)")
                    .build()

                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                    val body = resp.body ?: throw IllegalStateException("Empty download body")
                    val total = body.contentLength()
                    var downloaded = 0L
                    var lastPct = -1

                    BufferedOutputStream(FileOutputStream(archiveFile), 64 * 1024).use { bos ->
                        body.byteStream().use { ins ->
                            val buf = ByteArray(32 * 1024)
                            while (true) {
                                val n = ins.read(buf)
                                if (n == -1) break
                                bos.write(buf, 0, n)
                                downloaded += n
                                if (total > 0) {
                                    val pct = ((downloaded * 74L) / total).toInt().coerceIn(2, 74)
                                    if (pct != lastPct) {
                                        lastPct = pct
                                        val mb = downloaded / (1024.0 * 1024.0)
                                        val totMb = total / (1024.0 * 1024.0)
                                        onProgress(pct, String.format(Locale.US, "Downloading %.1f / %.1f MB...", mb, totMb))
                                    }
                                }
                            }
                        }
                    }
                }

                onProgress(76, "Extracting neural voice files (please wait)...")
                extractTarBz2Atomically(archiveFile, stagingRoot) { fileCount ->
                    val pct = (76 + (fileCount / 22)).coerceIn(76, 98)
                    onProgress(pct, "Extracting voice files ($fileCount files unpacked)...")
                }
                archiveFile.delete()

                // Locate extracted directory inside stagingRoot
                val extractedDir = File(stagingRoot, option.folderName).takeIf { isValidPackDir(it, option.architecture) }
                    ?: stagingRoot.listFiles()?.firstOrNull { it.isDirectory && isValidPackDir(it, option.architecture) }
                    ?: throw IllegalStateException("Extraction incomplete (missing .onnx, tokens.txt, or espeak-ng-data/phontab).")

                File(extractedDir, COMPLETE_MARKER).writeText("ok")
                if (finalDir.exists()) finalDir.deleteRecursively()
                if (!extractedDir.renameTo(finalDir)) {
                    extractedDir.copyRecursively(finalDir, overwrite = true)
                }
                stagingRoot.deleteRecursively()

                val verified = findInstalledPackDir(option)
                    ?: throw IllegalStateException("Voice pack validation failed after extraction.")
                prefs.selectedSherpaVoicePackId = option.name
                onProgress(100, "Installed & verified: ${option.folderName}")
                return@withContext Result.success(verified)
            } catch (e: Exception) {
                lastError = e
                try { archiveFile.delete() } catch (_: Exception) {}
                try { stagingRoot.deleteRecursively() } catch (_: Exception) {}
            }
        }
        Result.failure(lastError ?: IllegalStateException("Voice pack download failed"))
    }

    private fun extractTarBz2Atomically(
        archive: File,
        destRoot: File,
        onFileExtracted: (Int) -> Unit
    ) {
        val canonicalRoot = destRoot.canonicalPath + File.separator
        var extractedCount = 0
        FileInputStream(archive).use { fis ->
            BufferedInputStream(fis, 64 * 1024).use { bis ->
                BZip2CompressorInputStream(bis, true).use { bzis ->
                    TarArchiveInputStream(bzis).use { tis ->
                        var entry = tis.nextEntry
                        val buf = ByteArray(32 * 1024)
                        while (entry != null) {
                            val cleanName = entry.name.trimStart('/')
                            val outFile = File(destRoot, cleanName)
                            if (!outFile.canonicalPath.startsWith(canonicalRoot)) {
                                entry = tis.nextEntry
                                continue
                            }
                            if (entry.isDirectory) {
                                outFile.mkdirs()
                            } else if (entry.isFile) {
                                outFile.parentFile?.mkdirs()
                                BufferedOutputStream(FileOutputStream(outFile), 32 * 1024).use { fos ->
                                    while (true) {
                                        val n = tis.read(buf)
                                        if (n == -1) break
                                        fos.write(buf, 0, n)
                                    }
                                }
                                extractedCount++
                                if (extractedCount == 1 || extractedCount % 25 == 0) {
                                    onFileExtracted(extractedCount)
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
