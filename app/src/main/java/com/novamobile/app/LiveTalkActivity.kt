package com.novamobile.app

import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.novamobile.app.ui.NovaOrbView
import com.novamobile.app.voice.VoiceInputManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class LiveTalkActivity : AppCompatActivity() {

    private lateinit var orb: NovaOrbView
    private lateinit var tvState: TextView
    private lateinit var tvTranscript: TextView
    private lateinit var btnPause: Button
    private lateinit var voiceInput: VoiceInputManager

    private var activeJob: Job? = null
    private var paused = false
    private var closing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_live_talk)

        orb = findViewById(R.id.liveTalkOrb)
        tvState = findViewById(R.id.tvLiveTalkState)
        tvTranscript = findViewById(R.id.tvLiveTalkTranscript)
        btnPause = findViewById(R.id.btnLiveTalkMute)
        voiceInput = VoiceInputManager(this)

        findViewById<TextView>(R.id.btnCloseLiveTalk).setOnClickListener {
            closing = true
            finish()
        }

        findViewById<Button>(R.id.btnLiveTalkInterrupt).setOnClickListener {
            val app = application as NovaApplication
            app.ttsManager.stop()
            activeJob?.cancel()
            paused = false
            btnPause.text = "PAUSE"
            beginListeningLoop()
        }

        btnPause.setOnClickListener {
            val app = application as NovaApplication
            paused = !paused
            if (paused) {
                btnPause.text = "RESUME"
                app.ttsManager.stop()
                voiceInput.stopListening()
                tvState.text = "PAUSED"
                orb.setMode(NovaOrbView.Mode.IDLE)
            } else {
                btnPause.text = "PAUSE"
                beginListeningLoop()
            }
        }

        beginListeningLoop()
    }

    private fun beginListeningLoop() {
        if (paused || closing || isFinishing) return
        val app = application as NovaApplication
        tvState.text = "LISTENING..."
        orb.setMode(NovaOrbView.Mode.LISTENING)
        voiceInput.startListening(
            onPartial = { text ->
                runOnUiThread {
                    if (text.isNotBlank()) tvTranscript.text = "You: $text"
                }
            },
            onFinal = { text ->
                runOnUiThread {
                    if (text.isBlank()) {
                        beginListeningLoop()
                        return@runOnUiThread
                    }
                    tvTranscript.text = "You: $text"
                    handleTurn(app, text)
                }
            },
            onError = { msg ->
                runOnUiThread {
                    tvState.text = "MIC: $msg"
                    orb.setMode(NovaOrbView.Mode.IDLE)
                }
            }
        )
    }

    private fun handleTurn(app: NovaApplication, prompt: String) {
        activeJob?.cancel()
        tvState.text = "THINKING..."
        orb.setMode(NovaOrbView.Mode.THINKING)
        activeJob = lifecycleScope.launch {
            try {
                val reply = app.aiOrchestrator.processPrompt(prompt, emptyList())
                val replyText = reply.text
                tvTranscript.text = "You: $prompt\n\nNova: $replyText"
                tvState.text = "SPEAKING..."
                orb.setMode(NovaOrbView.Mode.SPEAKING)
                app.ttsManager.speak(replyText)
            } catch (e: Exception) {
                tvTranscript.text = "Error: ${e.message}"
            } finally {
                if (!paused && !closing && !isFinishing) {
                    beginListeningLoop()
                }
            }
        }
    }

    override fun onDestroy() {
        closing = true
        activeJob?.cancel()
        voiceInput.stopListening()
        (application as NovaApplication).ttsManager.stop()
        super.onDestroy()
    }
}
