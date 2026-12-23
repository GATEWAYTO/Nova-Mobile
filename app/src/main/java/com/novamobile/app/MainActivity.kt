package com.novamobile.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.novamobile.app.data.ChatMessage
import com.novamobile.app.data.PrefsManager
import com.novamobile.app.ui.ChatAdapter
import com.novamobile.app.ui.NovaOrbView
import com.novamobile.app.ui.PermissionManager
import com.novamobile.app.ui.SystemMonitor
import com.novamobile.app.visual.VisualPhoto
import com.novamobile.app.voice.NovaWakeWordService
import com.novamobile.app.voice.VoiceInputManager
import com.novamobile.app.voice.VoskModelDownloader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: PrefsManager
    private lateinit var systemMonitor: SystemMonitor
    private lateinit var voiceInputManager: VoiceInputManager
    private lateinit var chatAdapter: ChatAdapter

    private lateinit var tvSystemMeter: TextView
    private lateinit var tvOrbStatus: TextView
    private lateinit var novaOrb: NovaOrbView
    private lateinit var rvChat: RecyclerView
    private lateinit var etPrompt: EditText
    private lateinit var chipQuickMode: TextView
    private lateinit var chipVisualMode: TextView
    private lateinit var chipCloudFirst: TextView
    private lateinit var chipWakeService: TextView

    private var statsJob: Job? = null
    private var queryJob: Job? = null

    private val wakeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == NovaWakeWordService.ACTION_WAKE_TRIGGERED) {
                val inlineCmd = intent.getStringExtra(NovaWakeWordService.EXTRA_COMMAND).orEmpty()
                if (inlineCmd.isNotBlank()) submitPrompt(inlineCmd) else startVoiceCapture()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = PrefsManager(this)
        if (!prefs.isSetupComplete || !PermissionManager.hasCorePermissions(this)) {
            startActivity(Intent(this, SetupWizardActivity::class.java)); finish(); return
        }
        setContentView(R.layout.activity_main)
        systemMonitor = SystemMonitor(this)
        voiceInputManager = VoiceInputManager(this, lifecycleScope)
        bindViews(); setupListeners(); loadInitialChat(); refreshModeChips()
    }

    private fun bindViews() {
        tvSystemMeter = findViewById(R.id.tvSystemMeter)
        tvOrbStatus = findViewById(R.id.tvOrbStatus)
        novaOrb = findViewById(R.id.novaOrb)
        rvChat = findViewById(R.id.rvChat)
        etPrompt = findViewById(R.id.etPrompt)
        chipQuickMode = findViewById(R.id.chipQuickMode)
        chipVisualMode = findViewById(R.id.chipVisualMode)
        chipCloudFirst = findViewById(R.id.chipCloudFirst)
        chipWakeService = findViewById(R.id.chipWakeService)
        chatAdapter = ChatAdapter { openPhotoViewer(it) }
        rvChat.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        rvChat.adapter = chatAdapter
    }

    private fun setupListeners() {
        val app = application as NovaApplication
        findViewById<TextView>(R.id.btnSettings).setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        findViewById<TextView>(R.id.btnClearChat).setOnClickListener {
            app.dbHelper.clearChatHistory(); chatAdapter.clear(); app.ttsManager.stopSpeaking()
            Toast.makeText(this, "Chat history cleared", Toast.LENGTH_SHORT).show()
        }
        chipQuickMode.setOnClickListener { prefs.quickAnswerMode = !prefs.quickAnswerMode; refreshModeChips() }
        chipVisualMode.setOnClickListener { prefs.visualModeForced = !prefs.visualModeForced; refreshModeChips() }
        chipCloudFirst.setOnClickListener { prefs.cloudFirst = !prefs.cloudFirst; refreshModeChips() }
        chipWakeService.setOnClickListener { toggleWakeWordService() }
        novaOrb.setOnClickListener { app.ttsManager.stopSpeaking(); startVoiceCapture() }
        findViewById<Button>(R.id.btnMic).setOnClickListener { app.ttsManager.stopSpeaking(); startVoiceCapture() }
        findViewById<Button>(R.id.btnSend).setOnClickListener {
            val text = etPrompt.text.toString().trim()
            if (text.isNotEmpty()) { etPrompt.setText(""); submitPrompt(text) }
        }
        etPrompt.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                val text = etPrompt.text.toString().trim()
                if (text.isNotEmpty()) { etPrompt.setText(""); submitPrompt(text) }
                true
            } else false
        }
        app.ttsManager.setSpeakingListener { speaking ->
            runOnUiThread {
                novaOrb.setOrbState(if (speaking) NovaOrbView.OrbState.SPEAKING else NovaOrbView.OrbState.IDLE)
                tvOrbStatus.text = if (speaking) "Speaking..." else getString(R.string.wake_word_hint)
            }
        }
    }

    private fun loadInitialChat() {
        val app = application as NovaApplication
        lifecycleScope.launch(Dispatchers.IO) {
            val messages = app.dbHelper.getRecentMessages(200)
            withContext(Dispatchers.Main) {
                chatAdapter.setMessages(messages)
                if (messages.isNotEmpty()) rvChat.scrollToPosition(messages.lastIndex)
            }
        }
    }

    private fun startVoiceCapture() {
        if (!PermissionManager.hasMicPermission(this)) { startActivity(Intent(this, SetupWizardActivity::class.java)); return }
        val app = application as NovaApplication
        app.ttsManager.playWakeChime()
        novaOrb.setOrbState(NovaOrbView.OrbState.LISTENING); tvOrbStatus.text = "Listening... speak now"
        voiceInputManager.startSingleShotListening(
            onPartial = { tvOrbStatus.text = it },
            onAmplitude = { novaOrb.setAmplitude(it) },
            onResult = { novaOrb.setAmplitude(0f); submitPrompt(it) },
            onError = { novaOrb.setAmplitude(0f); novaOrb.setOrbState(NovaOrbView.OrbState.IDLE); tvOrbStatus.text = it }
        )
    }

    private fun submitPrompt(query: String) {
        val app = application as NovaApplication
        queryJob?.cancel()
        val userMsg = ChatMessage(role = "user", content = query)
        val historySnapshot = chatAdapter.getHistorySnapshot()
        chatAdapter.addMessage(userMsg)
        val placeholderIdx = chatAdapter.addMessage(ChatMessage(role = "assistant", content = "Thinking...", sourceLabel = "NOVA"))
        rvChat.scrollToPosition(placeholderIdx)
        novaOrb.setOrbState(NovaOrbView.OrbState.THINKING); tvOrbStatus.text = "Thinking..."

        queryJob = lifecycleScope.launch {
            withContext(Dispatchers.IO) { app.dbHelper.insertMessage(userMsg) }
            val response = app.orchestrator.handleUserQuery(
                userQuery = query, history = historySnapshot,
                onStatusUpdate = { status -> runOnUiThread { tvOrbStatus.text = status } },
                onPartialUpdate = { partial ->
                    runOnUiThread { chatAdapter.updateMessageAt(placeholderIdx, ChatMessage(role = "assistant", content = partial, sourceLabel = "NOVA • Streaming")) }
                }
            )
            val finalMsg = ChatMessage(role = "assistant", content = response.text, sourceLabel = response.providerLabel, photos = response.photos, isCorrupted = response.isCorrupted)
            chatAdapter.updateMessageAt(placeholderIdx, finalMsg)
            rvChat.scrollToPosition(placeholderIdx)
            if (!response.isCorrupted) withContext(Dispatchers.IO) { app.dbHelper.insertMessage(finalMsg) }
            novaOrb.setOrbState(NovaOrbView.OrbState.IDLE); tvOrbStatus.text = getString(R.string.wake_word_hint)
            if (prefs.speakReplies && response.text.isNotBlank()) app.ttsManager.speak(response.text)
        }
    }

    private fun toggleWakeWordService() {
        if (NovaWakeWordService.isRunning) {
            startService(Intent(this, NovaWakeWordService::class.java).setAction(NovaWakeWordService.ACTION_STOP))
            prefs.wakeWordServiceEnabled = false
            Toast.makeText(this, "Background OpenNova listener stopped", Toast.LENGTH_SHORT).show()
        } else {
            if (VoskModelDownloader(this).findInstalledModelDir() == null) {
                Toast.makeText(this, "Install an offline Vosk model in Setup Wizard first.", Toast.LENGTH_LONG).show()
                startActivity(Intent(this, SetupWizardActivity::class.java)); return
            }
            ContextCompat.startForegroundService(this, Intent(this, NovaWakeWordService::class.java).setAction(NovaWakeWordService.ACTION_START))
            prefs.wakeWordServiceEnabled = true
            Toast.makeText(this, "Listening strictly for \"OpenNova\" in background", Toast.LENGTH_SHORT).show()
        }
        rvChat.postDelayed({ refreshModeChips() }, 350L)
    }

    private fun refreshModeChips() {
        styleChip(chipQuickMode, prefs.quickAnswerMode, if (prefs.quickAnswerMode) "Quick Q&A: ON" else "Quick Q&A: OFF")
        styleChip(chipVisualMode, prefs.visualModeForced, if (prefs.visualModeForced) "Visual Mode: ALWAYS" else "Visual Mode: AUTO")
        styleChip(chipCloudFirst, prefs.cloudFirst, if (prefs.cloudFirst) "Cloud-First" else "Local-First")
        val wakeActive = NovaWakeWordService.isRunning || prefs.wakeWordServiceEnabled
        styleChip(chipWakeService, wakeActive, if (wakeActive) "OpenNova BG: ON" else "OpenNova BG: OFF")
    }

    private fun styleChip(tv: TextView, active: Boolean, label: String) {
        tv.text = label
        tv.setBackgroundResource(if (active) R.drawable.bg_chip_on else R.drawable.bg_chip_off)
        tv.setTextColor(ContextCompat.getColor(this, if (active) R.color.nova_cyan else R.color.text_secondary))
    }

    private fun openPhotoViewer(photo: VisualPhoto) {
        startActivity(Intent(this, PhotoViewerActivity::class.java).apply {
            putExtra(PhotoViewerActivity.EXTRA_URL, photo.fullUrl)
            putExtra(PhotoViewerActivity.EXTRA_TITLE, photo.title)
            putExtra(PhotoViewerActivity.EXTRA_CAPTION, photo.caption)
            putExtra(PhotoViewerActivity.EXTRA_SOURCE, photo.sourceUrl)
        })
    }

    override fun onResume() {
        super.onResume()
        NovaWakeWordService.isMainUiForeground = true
        refreshModeChips()
        if (queryJob?.isActive != true) {
            loadInitialChat()
        }
        ContextCompat.registerReceiver(this, wakeReceiver, IntentFilter(NovaWakeWordService.ACTION_WAKE_TRIGGERED), ContextCompat.RECEIVER_NOT_EXPORTED)
        statsJob?.cancel()
        statsJob = lifecycleScope.launch {
            while (isActive) {
                tvSystemMeter.text = withContext(Dispatchers.IO) { systemMonitor.readStats().formatCompact() }
                delay(2500L)
            }
        }
    }

    override fun onPause() {
        NovaWakeWordService.isMainUiForeground = false
        statsJob?.cancel(); voiceInputManager.stop()
        try { unregisterReceiver(wakeReceiver) } catch (_: Exception) {}
        super.onPause()
    }
}
