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
        voiceInput = VoiceInputManager(this, lifecycleScope)

        findViewById<TextView>(R.id.btnCloseLiveTalk).setOnClickListener {
            closing = true
            finish()
        }

        findViewById<Button>(R.id.btnLiveTalkInterrupt).setOnClickListener {
            val app = application as NovaApplication
            app.ttsManager.stopSpeaking()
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
                app.ttsManager.stopSpeaking()
                voiceInput.stop()
                tvState.text = "PAUSED"
                orb.setOrbState(NovaOrbView.OrbState.IDLE)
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
        orb.setOrbState(NovaOrbView.OrbState.LISTENING)
        voiceInput.startSingleShotListening(
            onPartial = { text ->
                runOnUiThread {
                    if (text.isNotBlank()) tvTranscript.text = "You: $text"
                }
            },
            onAmplitude = { amp ->
                runOnUiThread { orb.setAmplitude(amp) }
            },
            onResult = { text ->
                runOnUiThread {
                    orb.setAmplitude(0f)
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
                    orb.setAmplitude(0f)
                    tvState.text = "MIC: $msg"
                    orb.setOrbState(NovaOrbView.OrbState.IDLE)
                }
            }
        )
    }

    private fun handleTurn(app: NovaApplication, prompt: String) {
        activeJob?.cancel()
        tvState.text = "THINKING..."
        orb.setOrbState(NovaOrbView.OrbState.THINKING)
        activeJob = lifecycleScope.launch {
            try {
                val history = app.dbHelper.getRecentMessages(10)
                val reply = app.orchestrator.handleUserQuery(
                    userQuery = prompt,
                    history = history,
                    onStatusUpdate = { st -> runOnUiThread { tvState.text = st.uppercase() } },
                    onPartialUpdate = { partial ->
                        runOnUiThread { tvTranscript.text = "You: $prompt\n\nNova: $partial" }
                    }
                )
                val replyText = reply.text
                runOnUiThread {
                    tvTranscript.text = "You: $prompt\n\nNova: $replyText"
                    tvState.text = "SPEAKING..."
                    orb.setOrbState(NovaOrbView.OrbState.SPEAKING)
                }
                app.ttsManager.speakAndAwait(replyText)
            } catch (e: Exception) {
                runOnUiThread { tvTranscript.text = "Error: ${e.message}" }
            } finally {
                if (!paused && !closing && !isFinishing) {
                    runOnUiThread { beginListeningLoop() }
                }
            }
        }
    }

    override fun onDestroy() {
        closing = true
        activeJob?.cancel()
        voiceInput.stop()
        (application as NovaApplication).ttsManager.stopSpeaking()
        super.onDestroy()
    }
}
