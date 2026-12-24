package com.novamobile.app.voice

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.novamobile.app.data.PrefsManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class VoiceInputManager(private val context: Context, private val scope: CoroutineScope) {
    private val prefs = PrefsManager(context)
    private val voskDownloader = VoskModelDownloader(context)
    private val voskEngine = VoskWakeWordEngine(context)
    private var androidRecognizer: SpeechRecognizer? = null

    fun startSingleShotListening(
        onPartial: (String) -> Unit,
        onAmplitude: (Float) -> Unit,
        onResult: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        stop()
        // If Online Hinglish Mic is enabled and device is online, prefer Google Hinglish STT with automatic Vosk fallback
        if (prefs.onlineHinglishMic && isNetworkAvailable() && SpeechRecognizer.isRecognitionAvailable(context)) {
            startAndroidSpeechRecognizer(
                allowFallbackToVosk = true,
                onPartial = onPartial,
                onAmplitude = onAmplitude,
                onResult = onResult,
                onError = onError
            )
            return
        }
        startVoskSingleShot(onPartial, onAmplitude, onResult, onError)
    }

    private fun startVoskSingleShot(
        onPartial: (String) -> Unit,
        onAmplitude: (Float) -> Unit,
        onResult: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        val voskModelDir = voskDownloader.findInstalledModelDir()
        if (voskModelDir != null) {
            voskEngine.start(scope, voskModelDir, false, object : VoskWakeWordEngine.Listener {
                override fun onWakeWordDetected(inlineCommand: String) {}
                override fun onPartialCommand(partialText: String) { scope.launch(Dispatchers.Main) { onPartial(partialText) } }
                override fun onFinalCommand(commandText: String) { scope.launch(Dispatchers.Main) { onResult(commandText) } }
                override fun onAudioAmplitude(level01: Float) { scope.launch(Dispatchers.Main) { onAmplitude(level01) } }
                override fun onEngineError(message: String) {
                    scope.launch(Dispatchers.Main) {
                        startAndroidSpeechRecognizer(false, onPartial, onAmplitude, onResult, onError)
                    }
                }
            })
        } else {
            startAndroidSpeechRecognizer(false, onPartial, onAmplitude, onResult, onError)
        }
    }

    private fun startAndroidSpeechRecognizer(
        allowFallbackToVosk: Boolean,
        onPartial: (String) -> Unit,
        onAmplitude: (Float) -> Unit,
        onResult: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            if (allowFallbackToVosk) {
                startVoskSingleShot(onPartial, onAmplitude, onResult, onError)
            } else {
                onError("No offline Vosk model installed and Android SpeechRecognizer unavailable.")
            }
            return
        }
        val sr = SpeechRecognizer.createSpeechRecognizer(context)
        androidRecognizer = sr
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) { onAmplitude(((rmsdB + 2f) / 12f).coerceIn(0f, 1f)) }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(error: Int) {
                if (allowFallbackToVosk && voskDownloader.findInstalledModelDir() != null) {
                    try { sr.destroy() } catch (_: Exception) {}
                    androidRecognizer = null
                    startVoskSingleShot(onPartial, onAmplitude, onResult, onError)
                } else {
                    onError("Voice recognition error ($error). Install offline Vosk in Setup Wizard.")
                }
            }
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
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "en-IN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
        })
    }

    private fun isNetworkAvailable(): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            val active = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(active) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            false
        }
    }

    fun stop() {
        voskEngine.stop()
        try { androidRecognizer?.cancel(); androidRecognizer?.destroy() } catch (_: Exception) {}
        androidRecognizer = null
    }
}
