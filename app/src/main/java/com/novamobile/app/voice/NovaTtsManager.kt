package com.novamobile.app.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.novamobile.app.data.PrefsManager
import com.novamobile.app.keys.ApiKeyStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * Hybrid Voice Engine for Nova Mobile v2.1:
 * - Default Priority ("LOCAL_FIRST"): Offline Sherpa-ONNX (Piper VITS Hindi/English or Kokoro-82M)
 *   -> automatic fallback to Android built-in TextToSpeech (hi-IN / en-IN).
 * - Optional Cloud Mode ("CLOUD_SARVAM"): Sarvam AI Bulbul (v4-flash / v3) ONLY when explicitly
 *   selected in Settings -> automatic fallback to Local Sherpa-ONNX -> Android TTS if offline or out of credits.
 */
class NovaTtsManager(
    context: Context,
    private val keyStore: ApiKeyStore
) {
    private val appContext = context.applicationContext
    private val prefs = PrefsManager(appContext)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ttsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val sherpaEngine = SherpaTtsEngine(appContext)

    private var androidTts: TextToSpeech? = null
    @Volatile private var androidTtsReady = false
    @Volatile private var activeMediaPlayer: MediaPlayer? = null
    @Volatile private var activeTempFile: File? = null
    @Volatile private var speakJob: Job? = null
    private var onSpeakingStateChanged: ((Boolean) -> Unit)? = null

    init {
        androidTts = TextToSpeech(appContext) { status ->
            androidTtsReady = (status == TextToSpeech.SUCCESS)
            if (androidTtsReady) {
                androidTts?.setSpeechRate(1.02f)
                androidTts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) { notifySpeaking(true) }
                    override fun onDone(utteranceId: String?) { notifySpeaking(false) }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) { notifySpeaking(false) }
                })
            }
        }
    }

    fun setSpeakingListener(listener: (Boolean) -> Unit) {
        onSpeakingStateChanged = listener
    }

    private fun notifySpeaking(isSpeaking: Boolean) {
        mainHandler.post { onSpeakingStateChanged?.invoke(isSpeaking) }
    }

    fun playWakeChime() = playTone(ToneGenerator.TONE_PROP_ACK, 120)
    fun playStepTick() = playTone(ToneGenerator.TONE_PROP_BEEP, 70)
    fun playSuccessChime() = playTone(ToneGenerator.TONE_PROP_BEEP2, 160)
    fun playErrorTone() = playTone(ToneGenerator.TONE_PROP_NACK, 200)

    private fun playTone(tone: Int, durationMs: Int) {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 75)
            tg.startTone(tone, durationMs)
            mainHandler.postDelayed({
                try { tg.release() } catch (_: Exception) {}
            }, durationMs + 150L)
        } catch (_: Exception) {}
    }

    private fun resolveSpeechAudioAttributes(): AudioAttributes {
        val usage = if (prefs.blindAccessibleMode || prefs.useAccessibilityAudioStream) {
            AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY
        } else {
            AudioAttributes.USAGE_ASSISTANT
        }
        return AudioAttributes.Builder()
            .setUsage(usage)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }

    fun speak(text: String) {
        val clean = sanitizeSpokenText(text)
        if (clean.isBlank()) return
        stopSpeaking()

        speakJob = ttsScope.launch {
            val preferCloud = prefs.voicePriorityMode == "CLOUD_SARVAM" && keyStore.hasSarvamApiKey()
            if (preferCloud) {
                val cloudOk = trySpeakWithSarvam(clean)
                if (cloudOk) return@launch
            }
            speakLocalPriority(clean)
        }
    }

    /** Suspends until offline/cloud playback finishes — used by LiveTalkActivity continuous loop. */
    suspend fun speakAndAwait(text: String) {
        val clean = sanitizeSpokenText(text)
        if (clean.isBlank()) return
        stopSpeaking()
        withContext(Dispatchers.IO) {
            val preferCloud = prefs.voicePriorityMode == "CLOUD_SARVAM" && keyStore.hasSarvamApiKey()
            if (preferCloud && trySpeakWithSarvam(clean)) {
                val deadline = System.currentTimeMillis() + 30_000L
                while (activeMediaPlayer != null && System.currentTimeMillis() < deadline) {
                    try { kotlinx.coroutines.delay(120L) } catch (_: Exception) { break }
                }
                return@withContext
            }
            if (sherpaEngine.hasInstalledOfflineVoice()) {
                val ok = sherpaEngine.speakOffline(clean, prefs.sarvamPace) { notifySpeaking(it) }
                if (ok) return@withContext
            }
            speakWithAndroidTts(clean, TextToSpeech.QUEUE_FLUSH)
            val estMs = (clean.length * 65L).coerceIn(1200L, 12_000L)
            try { kotlinx.coroutines.delay(estMs) } catch (_: Exception) {}
        }
    }

    fun speakQueued(text: String) {
        val clean = sanitizeSpokenText(text)
        if (clean.isBlank()) return
        if (prefs.voicePriorityMode == "LOCAL_FIRST" && !sherpaEngine.hasInstalledOfflineVoice()) {
            speakWithAndroidTts(clean, TextToSpeech.QUEUE_ADD)
        } else {
            speak(clean)
        }
    }

    suspend fun testLocalVoice(sampleText: String): String {
        stopSpeaking()
        val clean = sanitizeSpokenText(sampleText)
        if (sherpaEngine.hasInstalledOfflineVoice()) {
            val ok = sherpaEngine.speakOffline(clean, prefs.sarvamPace) { notifySpeaking(it) }
            if (ok) {
                val pack = sherpaEngine.getPackManager().findAnyInstalledPack()?.first?.displayName ?: "Sherpa-ONNX"
                return "PASS (Offline Neural): Spoke via $pack"
            }
        }
        val err = sherpaEngine.lastError
        speakWithAndroidTts(clean, TextToSpeech.QUEUE_FLUSH)
        return if (!err.isNullOrBlank()) {
            "Sherpa failed ($err) — fell back to Android TTS."
        } else {
            "Using Android Built-In Offline TTS (download a Sherpa-ONNX pack above for neural Hindi/English voice)."
        }
    }

    suspend fun testSarvamCloudVoice(sampleText: String): String {
        stopSpeaking()
        val key = keyStore.sarvamApiKey.orEmpty()
        if (key.isBlank()) return "Save your Sarvam API key first."
        val res = SarvamBulbulClient.synthesizeWavBytes(
            apiKey = key,
            text = sampleText,
            model = prefs.sarvamModel,
            speaker = prefs.sarvamSpeaker,
            pace = prefs.sarvamPace.toDouble(),
            pitch = prefs.sarvamPitch.toDouble(),
            loudness = prefs.sarvamLoudness.toDouble()
        )
        if (res.isFailure) {
            return "FAIL: ${res.exceptionOrNull()?.message}"
        }
        val played = playWavBytes(res.getOrThrow())
        return if (played) {
            "PASS (Cloud): Playing via ${prefs.sarvamModel} (${SarvamBulbulClient.resolveValidSpeaker(prefs.sarvamModel, prefs.sarvamSpeaker)})"
        } else {
            "Audio received from Sarvam, but MediaPlayer failed to play it."
        }
    }

    private suspend fun speakLocalPriority(cleanText: String) {
        if (sherpaEngine.hasInstalledOfflineVoice()) {
            val ok = sherpaEngine.speakOffline(cleanText, prefs.sarvamPace) { notifySpeaking(it) }
            if (ok) return
        }
        speakWithAndroidTts(cleanText, TextToSpeech.QUEUE_FLUSH)
    }

    private suspend fun trySpeakWithSarvam(cleanText: String): Boolean {
        val key = keyStore.sarvamApiKey.orEmpty()
        if (key.isBlank()) return false
        val res = SarvamBulbulClient.synthesizeWavBytes(
            apiKey = key,
            text = cleanText,
            model = prefs.sarvamModel,
            speaker = prefs.sarvamSpeaker,
            pace = prefs.sarvamPace.toDouble(),
            pitch = prefs.sarvamPitch.toDouble(),
            loudness = prefs.sarvamLoudness.toDouble()
        )
        if (res.isFailure) return false
        return playWavBytes(res.getOrThrow())
    }

    private suspend fun playWavBytes(wavBytes: ByteArray): Boolean = withContext(Dispatchers.IO) {
        try {
            cleanupMediaPlayer()
            val tempFile = File(appContext.cacheDir, "nova_sarvam_${System.currentTimeMillis()}.wav")
            tempFile.writeBytes(wavBytes)
            activeTempFile = tempFile

            val player = MediaPlayer().apply {
                setAudioAttributes(resolveSpeechAudioAttributes())
                setDataSource(tempFile.absolutePath)
                setOnPreparedListener { mp ->
                    notifySpeaking(true)
                    mp.start()
                }
                setOnCompletionListener { mp ->
                    notifySpeaking(false)
                    try { mp.release() } catch (_: Exception) {}
                    if (activeMediaPlayer === mp) activeMediaPlayer = null
                    try { tempFile.delete() } catch (_: Exception) {}
                    if (activeTempFile === tempFile) activeTempFile = null
                }
                setOnErrorListener { mp, _, _ ->
                    notifySpeaking(false)
                    try { mp.release() } catch (_: Exception) {}
                    if (activeMediaPlayer === mp) activeMediaPlayer = null
                    try { tempFile.delete() } catch (_: Exception) {}
                    if (activeTempFile === tempFile) activeTempFile = null
                    true
                }
                prepareAsync()
            }
            activeMediaPlayer = player
            true
        } catch (_: Exception) {
            cleanupMediaPlayer()
            false
        }
    }

    private fun speakWithAndroidTts(cleanText: String, queueMode: Int) {
        if (!androidTtsReady || cleanText.isBlank()) return
        val locale = if (cleanText.any { it in '\u0900'..'\u097F' }) Locale("hi", "IN") else Locale("en", "IN")
        val langResult = androidTts?.setLanguage(locale)
        if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
            androidTts?.setLanguage(Locale("en", "IN"))
        }
        try { androidTts?.setAudioAttributes(resolveSpeechAudioAttributes()) } catch (_: Exception) {}
        androidTts?.setSpeechRate(prefs.sarvamPace.coerceIn(0.75f, 1.5f))
        androidTts?.speak(cleanText.take(1500), queueMode, null, UUID.randomUUID().toString())
    }

    private fun sanitizeSpokenText(text: String): String =
        text.replace(Regex("[*_`#]"), " ").replace(Regex("\\s+"), " ").trim().take(2400)

    private fun cleanupMediaPlayer() {
        try {
            activeMediaPlayer?.let { mp ->
                if (mp.isPlaying) mp.stop()
                mp.release()
            }
        } catch (_: Exception) {
        } finally {
            activeMediaPlayer = null
        }
        try { activeTempFile?.delete() } catch (_: Exception) {}
        activeTempFile = null
    }

    fun unloadOfflineTts() {
        sherpaEngine.unloadModelNow()
    }

    fun stopSpeaking() {
        speakJob?.cancel()
        speakJob = null
        sherpaEngine.stopPlayback()
        cleanupMediaPlayer()
        try { androidTts?.stop() } catch (_: Exception) {}
        notifySpeaking(false)
    }
}
