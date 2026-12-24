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
import java.util.concurrent.atomic.AtomicLong

/**
 * On-device neural TTS runner powered by Sherpa-ONNX (Piper VITS Hindi/English & Kokoro-82M).
 * Streams an entire reply phrase-by-phrase through ONE persistent AudioTrack so speech sounds
 * natural, never clips the end of a phrase, and never stops halfway through a long reply.
 */
class SherpaTtsEngine(private val context: Context) {

    data class SpokenPhrase(
        val text: String,
        val pauseAfterMs: Int
    )

    private val packManager = SherpaVoicePackManager(context)
    private val lock = Any()
    private val generation = AtomicLong(0L)

    @Volatile private var activeTts: OfflineTts? = null
    @Volatile private var loadedFolderPath: String? = null
    @Volatile private var loadedOption: SherpaVoicePackOption? = null
    @Volatile private var activeTrack: AudioTrack? = null
    @Volatile var lastError: String? = null
        private set

    fun hasInstalledOfflineVoice(): Boolean = packManager.findAnyInstalledPack() != null

    fun getPackManager(): SherpaVoicePackManager = packManager

    fun stopPlayback() {
        generation.incrementAndGet()
        val track = activeTrack
        activeTrack = null
        if (track != null) {
            try {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                    track.flush()
                    track.stop()
                }
            } catch (_: Exception) {
            } finally {
                try { track.release() } catch (_: Exception) {}
            }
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
        val myGen = generation.incrementAndGet()
        val pair = packManager.findAnyInstalledPack()
        if (pair == null) {
            lastError = "No verified offline voice pack installed (download on Setup screen or Settings)."
            return@withContext false
        }
        val (option, modelDir) = pair

        val tts = ensureLoaded(option, modelDir) ?: return@withContext false
        val safeSpeed = speed.coerceIn(0.6f, 1.8f)

        val phrases = splitIntoNaturalPhrases(text)
        if (phrases.isEmpty()) {
            lastError = "Nothing to speak."
            return@withContext false
        }

        onStateChanged?.invoke(true)
        var track: AudioTrack? = null
        var sampleRate = 22050
        var totalFramesWritten = 0L
        var spokeAny = false

        try {
            for (phrase in phrases) {
                if (generation.get() != myGen) break

                val speakable = phrase.text.trim()
                if (speakable.isEmpty() || speakable.none { it.isLetterOrDigit() }) continue

                val audio = try {
                    tts.generate(
                        text = speakable,
                        sid = option.defaultSpeakerId,
                        speed = safeSpeed
                    )
                } catch (t: Throwable) {
                    lastError = "${t.javaClass.simpleName}: ${t.message}"
                    continue
                }

                if (generation.get() != myGen) break
                if (audio.samples.isEmpty()) {
                    continue // Skip empty phrase and keep reading the rest of the reply
                }

                if (track == null || sampleRate != audio.sampleRate) {
                    // Drain and close old track only if sample rate actually changed
                    if (track != null) {
                        drainAndRelease(track, totalFramesWritten, sampleRate, myGen)
                        track = null
                        totalFramesWritten = 0L
                    }
                    sampleRate = audio.sampleRate.coerceIn(8000, 48000)
                    track = createStreamingTrack(sampleRate)
                    activeTrack = track
                    track.play()
                }

                val written = writeAllFloatPcm(track, audio.samples, myGen)
                totalFramesWritten += written
                if (written > 0) spokeAny = true

                // Add a natural phrase/sentence breath pause into the SAME continuous stream
                if (generation.get() == myGen && phrase.pauseAfterMs > 0) {
                    val silenceFrames = ((sampleRate * phrase.pauseAfterMs) / 1000).coerceIn(256, sampleRate)
                    totalFramesWritten += writeAllFloatPcm(track, FloatArray(silenceFrames), myGen)
                }
            }

            // Wait for the final phrase in the hardware buffer to finish speaking completely
            val finalTrack = track
            if (finalTrack != null && generation.get() == myGen && totalFramesWritten > 0L) {
                val tailFrames = (sampleRate * 0.16f).toInt().coerceAtLeast(1024)
                totalFramesWritten += writeAllFloatPcm(finalTrack, FloatArray(tailFrames), myGen)
                drainTrack(finalTrack, totalFramesWritten, sampleRate, myGen)
            }
        } catch (t: Throwable) {
            lastError = "${t.javaClass.simpleName}: ${t.message}"
        } finally {
            val trackToClose = track
            if (trackToClose != null) {
                if (activeTrack === trackToClose) activeTrack = null
                try { trackToClose.stop() } catch (_: Exception) {}
                try { trackToClose.release() } catch (_: Exception) {}
            }
            onStateChanged?.invoke(false)
        }
        spokeAny
    }

    private fun createStreamingTrack(sampleRate: Int): AudioTrack {
        val minBufBytes = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_FLOAT
        ).coerceAtLeast(8192)
        // Use a larger buffer so next phrase generation never starves playback
        val bufferBytes = maxOf(minBufBytes * 3, sampleRate * 4 / 2)
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(bufferBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    private fun writeAllFloatPcm(track: AudioTrack, samples: FloatArray, myGen: Long): Long {
        var offset = 0
        val step = 2048
        while (offset < samples.size && generation.get() == myGen) {
            val count = minOf(step, samples.size - offset)
            val written = try {
                track.write(samples, offset, count, AudioTrack.WRITE_BLOCKING)
            } catch (_: Exception) {
                break
            }
            if (written <= 0) break
            offset += written
        }
        return offset.toLong()
    }

    private fun drainTrack(track: AudioTrack, expectedFrames: Long, sampleRate: Int, myGen: Long) {
        val maxWaitMs = ((expectedFrames * 1000L) / sampleRate.coerceAtLeast(8000)) + 2000L
        val deadline = System.currentTimeMillis() + maxWaitMs.coerceAtMost(30_000L)
        while (generation.get() == myGen && System.currentTimeMillis() < deadline) {
            val head = try {
                track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
            } catch (_: Exception) {
                break
            }
            if (head >= expectedFrames - 128L) break
            try { Thread.sleep(25L) } catch (_: InterruptedException) { break }
        }
    }

    private fun drainAndRelease(track: AudioTrack, expectedFrames: Long, sampleRate: Int, myGen: Long) {
        drainTrack(track, expectedFrames, sampleRate, myGen)
        if (activeTrack === track) activeTrack = null
        try { track.stop() } catch (_: Exception) {}
        try { track.release() } catch (_: Exception) {}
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
                    OfflineTtsModelConfig(
                        kokoro = OfflineTtsKokoroModelConfig(
                            model = onnxFile.absolutePath,
                            voices = voicesFile.absolutePath,
                            tokens = tokensFile.absolutePath,
                            dataDir = espeakDir.absolutePath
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

    companion object {
        private const val MAX_PHRASE_CHARS = 90

        /**
         * Splits text into natural spoken phrases (breaking at sentences, newlines, commas,
         * semicolons, and spaces — never mid-word) with tuned breath pauses.
         */
        fun splitIntoNaturalPhrases(text: String): List<SpokenPhrase> {
            val cleaned = text
                .replace(Regex("[*_`#~()\\[\\]{}<>\"']+"), " ")
                .replace(Regex("[॥|]+"), ". ")
                .replace(Regex("\\n+"), ". ")
                .replace(Regex("[^\\p{L}\\p{M}\\p{N}\\s.,!?;:।—–-]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(6000)
            if (cleaned.isEmpty()) return emptyList()

            val sentences = cleaned.split(Regex("(?<=[.!?।])\\s+"))
            val out = mutableListOf<SpokenPhrase>()

            for (rawSentence in sentences) {
                val sentence = rawSentence.trim()
                if (sentence.isEmpty()) continue

                if (sentence.length <= MAX_PHRASE_CHARS) {
                    out.add(SpokenPhrase(sentence, pauseAfterMs = 200))
                    continue
                }

                // Split long sentences at natural clause boundaries (commas, colons, semicolons, dashes)
                val clauses = sentence.split(Regex("(?<=[,;:])\\s+|\\s+[—–-]\\s+"))
                val buffer = StringBuilder()
                for ((idx, rawClause) in clauses.withIndex()) {
                    val clause = rawClause.trim()
                    if (clause.isEmpty()) continue
                    val isLast = (idx == clauses.lastIndex)

                    if (clause.length > MAX_PHRASE_CHARS) {
                        if (buffer.isNotEmpty()) {
                            out.add(SpokenPhrase(buffer.toString().trim(), pauseAfterMs = 95))
                            buffer.clear()
                        }
                        val wordChunks = wrapByWords(clause, MAX_PHRASE_CHARS)
                        wordChunks.forEachIndexed { wIdx, wChunk ->
                            val lastWordChunk = isLast && (wIdx == wordChunks.lastIndex)
                            out.add(SpokenPhrase(wChunk, pauseAfterMs = if (lastWordChunk) 200 else 75))
                        }
                    } else if (buffer.isNotEmpty() && buffer.length + clause.length + 1 > MAX_PHRASE_CHARS) {
                        out.add(SpokenPhrase(buffer.toString().trim(), pauseAfterMs = 95))
                        buffer.clear()
                        buffer.append(clause)
                    } else {
                        if (buffer.isNotEmpty()) buffer.append(' ')
                        buffer.append(clause)
                    }
                }
                if (buffer.isNotEmpty()) {
                    out.add(SpokenPhrase(buffer.toString().trim(), pauseAfterMs = 200))
                }
            }
            return out
        }

        private fun splitLongWordSafely(word: String, maxWordChars: Int = 48): List<String> {
            if (word.length <= maxWordChars) return listOf(word)
            val parts = mutableListOf<String>()
            val cur = StringBuilder()
            var i = 0
            while (i < word.length) {
                val ch = word[i]
                cur.append(ch)
                i++
                // Keep Devanagari vowel signs / halant / combining marks attached to their base char
                while (i < word.length && (
                        Character.getType(word[i]) == Character.NON_SPACING_MARK.toInt() ||
                        Character.getType(word[i]) == Character.COMBINING_SPACING_MARK.toInt() ||
                        Character.getType(word[i]) == Character.ENCLOSING_MARK.toInt()
                    )
                ) {
                    cur.append(word[i])
                    i++
                }
                if (cur.length >= maxWordChars) {
                    parts.add(cur.toString())
                    cur.clear()
                }
            }
            if (cur.isNotEmpty()) parts.add(cur.toString())
            return parts
        }

        private fun wrapByWords(text: String, maxChars: Int): List<String> {
            val rawWords = text.split(Regex("\\s+")).filter { it.isNotBlank() }
            val words = rawWords.flatMap { splitLongWordSafely(it, maxWordChars = minOf(48, maxChars)) }
            val result = mutableListOf<String>()
            val line = StringBuilder()
            for (word in words) {
                if (line.isNotEmpty() && line.length + word.length + 1 > maxChars) {
                    result.add(line.toString())
                    line.clear()
                }
                if (line.isNotEmpty()) line.append(' ')
                line.append(word)
            }
            if (line.isNotEmpty()) result.add(line.toString())
            return result
        }

        // Preserved for unit-test compatibility
        fun splitIntoSpokenSentences(text: String, maxChunkChars: Int = 220): List<String> {
            val cleaned = text.replace(Regex("[*_`#]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(6000)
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
                    result.addAll(wrapByWords(p, maxChunkChars))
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
