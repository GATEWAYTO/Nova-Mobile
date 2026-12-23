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
import kotlinx.coroutines.withContext
import kotlin.math.sqrt

class MicLevelTester(private val context: Context) {

    private var job: Job? = null
    @Volatile
    private var running = false

    fun isRunning(): Boolean = running

    @SuppressLint("MissingPermission")
    fun start(
        scope: CoroutineScope,
        onLevel: (levelPercent: Int, rms: Double) -> Unit,
        onError: (String) -> Unit
    ) {
        if (running) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            onError("Microphone permission not granted yet.")
            return
        }

        running = true
        job = scope.launch(Dispatchers.IO) {
            val sampleRate = 16000
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(2048)

            var recorder: AudioRecord? = null
            try {
                recorder = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf
                )
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    withContext(Dispatchers.Main) { onError("Failed to initialize 16 kHz AudioRecord") }
                    return@launch
                }
                recorder.startRecording()
                val buf = ShortArray(1024)
                while (isActive && running) {
                    val read = recorder.read(buf, 0, buf.size)
                    if (read > 0) {
                        var sum = 0.0
                        for (i in 0 until read) {
                            val s = buf[i].toDouble()
                            sum += s * s
                        }
                        val rms = sqrt(sum / read)
                        val pct = ((rms / 3500.0) * 100.0).toInt().coerceIn(0, 100)
                        withContext(Dispatchers.Main) { onLevel(pct, rms) }
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { onError(e.message ?: "Mic test failed") }
            } finally {
                running = false
                try {
                    recorder?.stop()
                } catch (_: Exception) {
                }
                try {
                    recorder?.release()
                } catch (_: Exception) {
                }
            }
        }
    }

    fun stop() {
        running = false
        job?.cancel()
        job = null
    }
}
