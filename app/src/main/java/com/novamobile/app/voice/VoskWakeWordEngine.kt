package com.novamobile.app.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import kotlin.math.sqrt

/**
 * Low-RAM offline Vosk AudioRecord listener (16 kHz PCM mono).
 * Enforces STRICT single wake word ("OpenNova" / "open nova") before capturing command text.
 */
class VoskWakeWordEngine(private val context: Context) {

    interface Listener {
        fun onWakeWordDetected(inlineCommand: String)
        fun onPartialCommand(partialText: String)
        fun onFinalCommand(commandText: String)
        fun onAudioAmplitude(level01: Float)
        fun onEngineError(message: String)
    }

    private var listenJob: Job? = null
    @Volatile
    private var isListening = false
    @Volatile
    private var captureCommandMode = false
    @Volatile
    private var commandCaptureStartMs = 0L

    fun isRunning(): Boolean = isListening

    fun triggerDirectCommandCapture() {
        captureCommandMode = true
        commandCaptureStartMs = System.currentTimeMillis()
    }

    @SuppressLint("MissingPermission")
    fun start(
        scope: CoroutineScope,
        modelDir: File,
        requireWakeWord: Boolean,
        listener: Listener
    ) {
        if (isListening) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            listener.onEngineError("Microphone permission required")
            return
        }

        isListening = true
        captureCommandMode = !requireWakeWord
        if (captureCommandMode) commandCaptureStartMs = System.currentTimeMillis()

        listenJob = scope.launch(Dispatchers.IO) {
            var model: Model? = null
            var recognizer: Recognizer? = null
            var recorder: AudioRecord? = null
            try {
                LibVosk.setLogLevel(LogLevel.WARNINGS)
                model = Model(modelDir.absolutePath)
                recognizer = Recognizer(model, 16000.0f)

                val minBuf = AudioRecord.getMinBufferSize(
                    16000,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(4096)

                recorder = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    16000,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf
                )
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    listener.onEngineError("AudioRecord initialization failed")
                    return@launch
                }

                recorder.startRecording()
                val pcmBuffer = ShortArray(2048)

                while (isActive && isListening) {
                    val read = recorder.read(pcmBuffer, 0, pcmBuffer.size)
                    if (read <= 0) continue

                    // Lightweight amplitude calculation for Orb glow animation
                    var sum = 0.0
                    for (i in 0 until read step 4) {
                        val s = pcmBuffer[i].toDouble()
                        sum += s * s
                    }
                    val rms = sqrt(sum / (read / 4).coerceAtLeast(1))
                    listener.onAudioAmplitude((rms / 3000.0).toFloat().coerceIn(0f, 1f))

                    val isFinal = recognizer.acceptWaveForm(pcmBuffer, read)
                    if (isFinal) {
                        val text = extractJsonText(recognizer.result, "text")
                        if (text.isNotBlank()) {
                            if (!captureCommandMode) {
                                val wake = WakeWordMatcher.matchStrict(text)
                                if (wake.triggered) {
                                    listener.onWakeWordDetected(wake.trailingCommand)
                                    if (wake.trailingCommand.isNotBlank()) {
                                        listener.onFinalCommand(wake.trailingCommand)
                                        captureCommandMode = false
                                    } else {
                                        captureCommandMode = true
                                        commandCaptureStartMs = System.currentTimeMillis()
                                    }
                                    recognizer.reset()
                                }
                            } else {
                                listener.onFinalCommand(text)
                                captureCommandMode = !requireWakeWord
                                if (!requireWakeWord) {
                                    // Single-shot mode stops after one command
                                    isListening = false
                                }
                                recognizer.reset()
                            }
                        }
                    } else {
                        val partial = extractJsonText(recognizer.partialResult, "partial")
                        if (partial.isNotBlank()) {
                            if (!captureCommandMode) {
                                val wake = WakeWordMatcher.matchStrict(partial)
                                if (wake.triggered && wake.trailingCommand.isBlank()) {
                                    listener.onWakeWordDetected("")
                                    captureCommandMode = true
                                    commandCaptureStartMs = System.currentTimeMillis()
                                    recognizer.reset()
                                }
                            } else {
                                listener.onPartialCommand(partial)
                            }
                        }
                    }

                    // Timeout command capture after 10 seconds of silence in wake-word mode
                    if (requireWakeWord && captureCommandMode &&
                        System.currentTimeMillis() - commandCaptureStartMs > 10_000L
                    ) {
                        val leftover = extractJsonText(recognizer.finalResult, "text")
                        if (leftover.isNotBlank()) {
                            listener.onFinalCommand(leftover)
                        }
                        captureCommandMode = false
                        recognizer.reset()
                    }
                }
            } catch (e: Exception) {
                listener.onEngineError(e.message ?: "Offline Vosk engine error")
            } finally {
                isListening = false
                try {
                    recorder?.stop()
                } catch (_: Exception) {
                }
                try {
                    recorder?.release()
                } catch (_: Exception) {
                }
                try {
                    recognizer?.close()
                } catch (_: Exception) {
                }
                try {
                    model?.close()
                } catch (_: Exception) {
                }
            }
        }
    }

    fun stop() {
        isListening = false
        listenJob?.cancel()
        listenJob = null
    }

    private fun extractJsonText(json: String?, key: String): String {
        if (json.isNullOrBlank()) return ""
        return try {
            JSONObject(json).optString(key, "").trim()
        } catch (_: Exception) {
            ""
        }
    }
}
