package com.novamobile.app.voice

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.UUID

/**
 * Native Android TextToSpeech supporting Hindi (hi-IN), Indian English (en-IN),
 * and Hinglish auto-detection + ultra-lightweight acknowledgment chimes.
 */
class NovaTtsManager(context: Context) {

    private var tts: TextToSpeech? = null
    @Volatile
    private var ready = false
    private var onSpeakingStateChanged: ((Boolean) -> Unit)? = null

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            ready = (status == TextToSpeech.SUCCESS)
            if (ready) {
                tts?.setSpeechRate(1.02f)
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        onSpeakingStateChanged?.invoke(true)
                    }
                    override fun onDone(utteranceId: String?) {
                        onSpeakingStateChanged?.invoke(false)
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        onSpeakingStateChanged?.invoke(false)
                    }
                })
            }
        }
    }

    fun setSpeakingListener(listener: (Boolean) -> Unit) {
        onSpeakingStateChanged = listener
    }

    fun playWakeChime() {
        playTone(ToneGenerator.TONE_PROP_ACK, 120)
    }

    fun playDoneChime() {
        playTone(ToneGenerator.TONE_PROP_BEEP, 80)
    }

    private fun playTone(tone: Int, durationMs: Int) {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 75)
            tg.startTone(tone, durationMs)
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                try {
                    tg.release()
                } catch (_: Exception) {
                }
            }, durationMs + 150L)
        } catch (_: Exception) {
        }
    }

    fun speak(text: String) {
        if (!ready || text.isBlank()) return
        val clean = text
            .replace(Regex("[*_`#]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(1200)

        val locale = detectBestLocale(clean)
        val langResult = tts?.setLanguage(locale)
        if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
            tts?.setLanguage(Locale("en", "IN"))
        }
        tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, UUID.randomUUID().toString())
    }

    fun stopSpeaking() {
        try {
            tts?.stop()
        } catch (_: Exception) {
        }
        onSpeakingStateChanged?.invoke(false)
    }

    fun shutdown() {
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {
        }
        tts = null
        ready = false
    }

    private fun detectBestLocale(text: String): Locale {
        // Devanagari Unicode block (Hindi)
        val hasDevanagari = text.any { it in '\u0900'..'\u097F' }
        if (hasDevanagari) return Locale("hi", "IN")

        // Hinglish heuristic: prefer en-IN voice which handles Indian phonetics naturally
        return Locale("en", "IN")
    }
}
