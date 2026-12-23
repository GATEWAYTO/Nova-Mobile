package com.novamobile.app.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class VoiceInputManager(private val context: Context, private val scope: CoroutineScope) {
    private val voskDownloader = VoskModelDownloader(context)
    private val voskEngine = VoskWakeWordEngine(context)
    private var androidRecognizer: SpeechRecognizer? = null

    fun startSingleShotListening(onPartial: (String) -> Unit, onAmplitude: (Float) -> Unit, onResult: (String) -> Unit, onError: (String) -> Unit) {
        stop()
        val voskModelDir = voskDownloader.findInstalledModelDir()
        if (voskModelDir != null) {
            voskEngine.start(scope, voskModelDir, false, object : VoskWakeWordEngine.Listener {
                override fun onWakeWordDetected(inlineCommand: String) {}
                override fun onPartialCommand(partialText: String) { scope.launch(Dispatchers.Main) { onPartial(partialText) } }
                override fun onFinalCommand(commandText: String) { scope.launch(Dispatchers.Main) { onResult(commandText) } }
                override fun onAudioAmplitude(level01: Float) { scope.launch(Dispatchers.Main) { onAmplitude(level01) } }
                override fun onEngineError(message: String) { scope.launch(Dispatchers.Main) { startAndroidSpeechFallback(onPartial, onAmplitude, onResult, onError) } }
            })
        } else startAndroidSpeechFallback(onPartial, onAmplitude, onResult, onError)
    }

    private fun startAndroidSpeechFallback(onPartial: (String) -> Unit, onAmplitude: (Float) -> Unit, onResult: (String) -> Unit, onError: (String) -> Unit) {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            onError("No offline Vosk model installed and Android SpeechRecognizer unavailable."); return
        }
        val sr = SpeechRecognizer.createSpeechRecognizer(context)
        androidRecognizer = sr
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) { onAmplitude(((rmsdB + 2f) / 12f).coerceIn(0f, 1f)) }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(error: Int) { onError("Voice recognition error ($error). Install offline Vosk in Setup Wizard.") }
            override fun onResults(results: Bundle?) {
                val best = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                if (best.isNotBlank()) onResult(best) else onError("Didn't catch that.")
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val part = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                if (part.isNotBlank()) onPartial(part)
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        sr.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        })
    }

    fun stop() {
        voskEngine.stop()
        try { androidRecognizer?.cancel(); androidRecognizer?.destroy() } catch (_: Exception) {}
        androidRecognizer = null
    }
}
