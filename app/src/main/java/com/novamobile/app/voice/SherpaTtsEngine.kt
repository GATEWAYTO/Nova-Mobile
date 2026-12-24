package com.novamobile.app.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * On-device neural TTS runner powered by Sherpa-ONNX (Piper VITS Hindi/English & Kokoro-82M).
 * Lazy-loads the selected pack on demand, verifies espeak-ng-data/phontab, streams float PCM
 * via AudioTrack, exposes clear diagnostics on failure, and releases native memory on
 * TRIM_MEMORY_RUNNING_LOW for 2 GB RAM devices.
 */
class SherpaTtsEngine(private val context: Context) {

    private val packManager = SherpaVoicePackManager(context)
    private val lock = Any()

    @Volatile private var activeTts: OfflineTts? = null
    @Volatile private var loadedFolderPath: String? = null
    @Volatile private var loadedOption: SherpaVoicePackOption? = null
    @Volatile private var activeTrack: AudioTrack? = null
    @Volatile private var cancelled = false
    @Volatile var lastError: String? = null
        private set

    fun hasInstalledOfflineVoice(): Boolean = packManager.findAnyInstalledPack() != null

    fun getPackManager(): SherpaVoicePackManager = packManager

    fun stopPlayback() {
        cancelled = true
        try {
            activeTrack?.let { track ->
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                    track.flush()
                    track.stop()
                }
                track.release()
            }
        } catch (_: Exception) {
        } finally {
            activeTrack = null
        }
    }

    fun unloadModelNow() {
        stopPlayback()
        synchronized(lock) {
            try { activeTts?.release() } catch (_: Exception) {}
            activeTts = null
            loadedFolderPath = null
            loadedOption = null
        }
    }

    suspend fun speakOffline(
        text: String,
        speed: Float = 1.0f,
        onStateChanged: ((Boolean) -> Unit)? = null
    ): Boolean = withContext(Dispatchers.IO) {
        lastError = null
        val pair = packManager.findAnyInstalledPack()
        if (pair == null) {
            lastError = "No verified offline voice pack installed (download on Setup screen or Settings)."
            return@withContext false
        }
        val (option, modelDir) = pair

        cancelled = false
        val tts = ensureLoaded(option, modelDir) ?: return@withContext false
        val safeSpeed = speed.coerceIn(0.6f, 1.8f)

        val chunks = splitIntoSpokenSentences(text, maxChunkChars = 220)
        if (chunks.isEmpty()) {
            lastError = "Nothing to speak."
            return@withContext false
        }

        onStateChanged?.invoke(true)
        var spokeAny = false
        try {
            for (chunk in chunks) {
                if (cancelled) break
                val audio = tts.generate(
                    text = chunk,
                    sid = option.defaultSpeakerId,
                    speed = safeSpeed
                )
                if (cancelled) break
                if (audio.samples.isEmpty()) {
                    lastError = "Sherpa-ONNX returned 0 audio samples for chunk."
                    continue
                }
                playFloatPcm(audio.samples, audio.sampleRate)
                spokeAny = true
            }
        } catch (t: Throwable) {
            lastError = "${t.javaClass.simpleName}: ${t.message}"
            return@withContext false
        } finally {
            onStateChanged?.invoke(false)
        }
        spokeAny
    }

    private fun ensureLoaded(option: SherpaVoicePackOption, dir: File): OfflineTts? {
        synchronized(lock) {
            if (activeTts != null && loadedFolderPath == dir.absolutePath && loadedOption == option) {
                return activeTts
            }
            try { activeTts?.release() } catch (_: Exception) {}
            activeTts = null

            val onnxFile = dir.listFiles()?.firstOrNull { it.isFile && it.name.endsWith(".onnx") }
            if (onnxFile == null) {
                lastError = "Missing .onnx model file in ${dir.name}"
                return null
            }
            val tokensFile = File(dir, "tokens.txt")
            if (!tokensFile.exists()) {
                lastError = "Missing tokens.txt in ${dir.name}"
                return null
            }
            val espeakDir = File(dir, "espeak-ng-data")
            if (!File(espeakDir, "phontab").exists()) {
                lastError = "Incomplete espeak-ng-data in ${dir.name}. Delete and re-download the voice pack."
                return null
            }

            // Preload onnxruntime before sherpa-onnx-jni for maximum Android linker reliability
            try { System.loadLibrary("onnxruntime") } catch (_: Throwable) {}

            val modelConfig = when (option.architecture) {
                SherpaVoiceArchitecture.VITS_PIPER -> {
                    val lexiconFile = File(dir, "lexicon.txt")
                    OfflineTtsModelConfig(
                        vits = OfflineTtsVitsModelConfig(
                            model = onnxFile.absolutePath,
                            lexicon = if (lexiconFile.exists()) lexiconFile.absolutePath else "",
                            tokens = tokensFile.absolutePath,
                            dataDir = espeakDir.absolutePath
                        ),
                        numThreads = 2,
                        debug = false,
                        provider = "cpu"
                    )
                }

                SherpaVoiceArchitecture.KOKORO -> {
                    val voicesFile = File(dir, "voices.bin")
                    if (!voicesFile.exists()) {
                        lastError = "Missing voices.bin in ${dir.name}"
                        return null
                    }
                    val lexicons = listOf("lexicon-us-en.txt", "lexicon-gb-en.txt", "lexicon-zh.txt")
                        .map { File(dir, it) }
                        .filter { it.exists() }
                        .joinToString(",") { it.absolutePath }
                    OfflineTtsModelConfig(
                        kokoro = OfflineTtsKokoroModelConfig(
                            model = onnxFile.absolutePath,
                            voices = voicesFile.absolutePath,
                            tokens = tokensFile.absolutePath,
                            dataDir = espeakDir.absolutePath,
                            lexicon = lexicons
                        ),
                        numThreads = 2,
                        debug = false,
                        provider = "cpu"
                    )
                }
            }

            return try {
                val created = OfflineTts(assetManager = null, config = OfflineTtsConfig(model = modelConfig))
                activeTts = created
                loadedFolderPath = dir.absolutePath
                loadedOption = option
                lastError = null
                created
            } catch (t: Throwable) {
                lastError = "${t.javaClass.simpleName}: ${t.message}"
                null
            }
        }
    }

    private fun playFloatPcm(samples: FloatArray, sampleRate: Int) {
        val sr = sampleRate.coerceIn(8000, 48000)
        val minBufBytes = AudioTrack.getMinBufferSize(
            sr,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_FLOAT
        ).coerceAtLeast(4096)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(sr)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBufBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        activeTrack = track
        try {
            track.play()
            var offset = 0
            val step = 2048
            while (offset < samples.size && !cancelled) {
                val count = minOf(step, samples.size - offset)
                track.write(samples, offset, count, AudioTrack.WRITE_BLOCKING)
                offset += count
            }
            if (!cancelled) {
                try { track.stop() } catch (_: Exception) {}
            }
        } finally {
            try { track.release() } catch (_: Exception) {}
            if (activeTrack === track) activeTrack = null
        }
    }

    companion object {
        fun splitIntoSpokenSentences(text: String, maxChunkChars: Int = 220): List<String> {
            val cleaned = text.replace(Regex("[*_`#]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(2400)
            if (cleaned.isEmpty()) return emptyList()

            val rawParts = cleaned.split(Regex("(?<=[.!?।])\\s+"))
            val result = mutableListOf<String>()
            val current = StringBuilder()

            for (part in rawParts) {
                val p = part.trim()
                if (p.isEmpty()) continue
                if (current.isNotEmpty() && current.length + p.length + 1 > maxChunkChars) {
                    result.add(current.toString().trim())
                    current.clear()
                }
                if (p.length > maxChunkChars) {
                    if (current.isNotEmpty()) {
                        result.add(current.toString().trim())
                        current.clear()
                    }
                    p.chunked(maxChunkChars).forEach { result.add(it.trim()) }
                } else {
                    if (current.isNotEmpty()) current.append(' ')
                    current.append(p)
                }
            }
            if (current.isNotEmpty()) result.add(current.toString().trim())
            return result
        }
    }
}
