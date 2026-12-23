package com.novamobile.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.os.Bundle
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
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
import com.novamobile.app.ui.CockpitGlassDrawable
import com.novamobile.app.ui.NovaOrbView
import com.novamobile.app.ui.PermissionManager
import com.novamobile.app.visual.VisualPhoto
import com.novamobile.app.voice.NovaWakeWordService
import com.novamobile.app.voice.VoiceInputManager
import com.novamobile.app.voice.VoskModelDownloader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: PrefsManager
    private lateinit var voiceInputManager: VoiceInputManager
    private lateinit var chatAdapter: ChatAdapter

    private lateinit var pillTopLeft: TextView
    private lateinit var pillTopRight: TextView
    private lateinit var tvHudMode: TextView
    private lateinit var tvHudRoute: TextView
    private lateinit var tvHudVisual: TextView
    private lateinit var tvHudWake: TextView
    private lateinit var tvOrbStatus: TextView
    private lateinit var tvMemoryCount: TextView
    private lateinit var novaOrb: NovaOrbView
    private lateinit var rvChat: RecyclerView
    private lateinit var etPrompt: EditText

    private lateinit var ivDockQuick: ImageView
    private lateinit var tvDockQuick: TextView
    private lateinit var ivDockVisual: ImageView
    private lateinit var tvDockVisual: TextView
    private lateinit var ivDockRoute: ImageView
    private lateinit var tvDockRoute: TextView
    private lateinit var ivDockWake: ImageView
    private lateinit var tvDockWake: TextView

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
        voiceInputManager = VoiceInputManager(this, lifecycleScope)
        bindViews()
        applyGlassCockpitChrome()
        setupListeners()
        loadInitialChat()
        refreshModeChips()
    }

    private fun bindViews() {
        pillTopLeft = findViewById(R.id.pillTopLeft)
        pillTopRight = findViewById(R.id.pillTopRight)
        tvHudMode = findViewById(R.id.tvHudMode)
        tvHudRoute = findViewById(R.id.tvHudRoute)
        tvHudVisual = findViewById(R.id.tvHudVisual)
        tvHudWake = findViewById(R.id.tvHudWake)
        tvOrbStatus = findViewById(R.id.tvOrbStatus)
        tvMemoryCount = findViewById(R.id.tvMemoryCount)
        novaOrb = findViewById(R.id.novaOrb)
        rvChat = findViewById(R.id.rvChat)
        etPrompt = findViewById(R.id.etPrompt)

        ivDockQuick = findViewById(R.id.ivDockQuick)
        tvDockQuick = findViewById(R.id.tvDockQuick)
        ivDockVisual = findViewById(R.id.ivDockVisual)
        tvDockVisual = findViewById(R.id.tvDockVisual)
        ivDockRoute = findViewById(R.id.ivDockRoute)
        tvDockRoute = findViewById(R.id.tvDockRoute)
        ivDockWake = findViewById(R.id.ivDockWake)
        tvDockWake = findViewById(R.id.tvDockWake)

        chatAdapter = ChatAdapter { openPhotoViewer(it) }
        rvChat.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        rvChat.adapter = chatAdapter
    }

    private fun applyGlassCockpitChrome() {
        val d = resources.displayMetrics.density
        findViewById<LinearLayout>(R.id.cockpitOuterFrame).background = CockpitGlassDrawable(
            fillColor = Color.parseColor("#E602060C"),
            borderColor = Color.parseColor("#7338BDF8"),
            glowColor = Color.parseColor("#9BE7FF"),
            chamferPx = 18f * d,
            borderWidthPx = 1.2f * d,
            drawLightBars = true,
            drawCornerTicks = true
        )
        findViewById<LinearLayout>(R.id.clockBezel).background = CockpitGlassDrawable(
            fillColor = Color.parseColor("#D9061626"),
            borderColor = Color.parseColor("#A838BDF8"),
            glowColor = Color.parseColor("#E0F7FF"),
            chamferPx = 9f * d,
            borderWidthPx = 1.1f * d,
            drawLightBars = true,
            drawCornerTicks = false
        )
        val sideCardDrawableLeft = CockpitGlassDrawable(
            fillColor = Color.parseColor("#B805101C"),
            borderColor = Color.parseColor("#5C38BDF8"),
            glowColor = Color.parseColor("#9BE7FF"),
            chamferPx = 10f * d,
            borderWidthPx = 1f * d,
            drawLightBars = false,
            drawCornerTicks = true
        )
        val sideCardDrawableRight = CockpitGlassDrawable(
            fillColor = Color.parseColor("#B805101C"),
            borderColor = Color.parseColor("#5C38BDF8"),
            glowColor = Color.parseColor("#9BE7FF"),
            chamferPx = 10f * d,
            borderWidthPx = 1f * d,
            drawLightBars = false,
            drawCornerTicks = true
        )
        findViewById<LinearLayout>(R.id.cardLeftHud).background = sideCardDrawableLeft
        findViewById<LinearLayout>(R.id.cardRightHud).background = sideCardDrawableRight
        findViewById<LinearLayout>(R.id.bottomIconDock).background = CockpitGlassDrawable(
            fillColor = Color.parseColor("#CC040E18"),
            borderColor = Color.parseColor("#6638BDF8"),
            glowColor = Color.parseColor("#9BE7FF"),
            chamferPx = 12f * d,
            borderWidthPx = 1f * d,
            drawLightBars = true,
            drawCornerTicks = false
        )
        pillTopLeft.background = CockpitGlassDrawable(
            fillColor = Color.parseColor("#B305101B"),
            borderColor = Color.parseColor("#4D38BDF8"),
            glowColor = Color.parseColor("#38BDF8"),
            chamferPx = 7f * d,
            borderWidthPx = 1f * d,
            drawLightBars = false,
            drawCornerTicks = false
        )
        pillTopRight.background = CockpitGlassDrawable(
            fillColor = Color.parseColor("#B305101B"),
            borderColor = Color.parseColor("#4D38BDF8"),
            glowColor = Color.parseColor("#38BDF8"),
            chamferPx = 7f * d,
            borderWidthPx = 1f * d,
            drawLightBars = false,
            drawCornerTicks = false
        )
    }

    private fun setupListeners() {
        val app = application as NovaApplication
        findViewById<LinearLayout>(R.id.btnSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        findViewById<LinearLayout>(R.id.btnClearChat).setOnClickListener {
            app.dbHelper.clearChatHistory()
            chatAdapter.clear()
            app.ttsManager.stopSpeaking()
            updateMemoryLine()
            Toast.makeText(this, "Chat history cleared", Toast.LENGTH_SHORT).show()
        }
        findViewById<LinearLayout>(R.id.chipQuickMode).setOnClickListener {
            prefs.quickAnswerMode = !prefs.quickAnswerMode
            refreshModeChips()
        }
        findViewById<LinearLayout>(R.id.chipVisualMode).setOnClickListener {
            prefs.visualModeForced = !prefs.visualModeForced
            refreshModeChips()
        }
        findViewById<LinearLayout>(R.id.chipCloudFirst).setOnClickListener {
            prefs.cloudFirst = !prefs.cloudFirst
            refreshModeChips()
        }
        pillTopRight.setOnClickListener {
            prefs.cloudFirst = !prefs.cloudFirst
            refreshModeChips()
        }
        findViewById<LinearLayout>(R.id.chipWakeService).setOnClickListener { toggleWakeWordService() }
        pillTopLeft.setOnClickListener { toggleWakeWordService() }
        novaOrb.setOnClickListener { app.ttsManager.stopSpeaking(); startVoiceCapture() }
        findViewById<LinearLayout>(R.id.btnMic).setOnClickListener {
            app.ttsManager.stopSpeaking()
            startVoiceCapture()
        }
        findViewById<ImageButton>(R.id.btnSend).setOnClickListener {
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
                tvOrbStatus.text = if (speaking) "TRANSMITTING // SPEAKING" else "STANDBY // SAY OPENNOVA OR TAP ORB"
            }
        }
    }

    private fun loadInitialChat() {
        val app = application as NovaApplication
        lifecycleScope.launch(Dispatchers.IO) {
            val messages = app.dbHelper.getRecentMessages(200)
            val totalCount = app.dbHelper.getTotalMessageCount()
            withContext(Dispatchers.Main) {
                chatAdapter.setMessages(messages)
                if (messages.isNotEmpty()) rvChat.scrollToPosition(messages.lastIndex)
                tvMemoryCount.text = "MEM: $totalCount"
            }
        }
    }

    private fun updateMemoryLine() {
        val app = application as NovaApplication
        lifecycleScope.launch(Dispatchers.IO) {
            val totalCount = app.dbHelper.getTotalMessageCount()
            withContext(Dispatchers.Main) {
                tvMemoryCount.text = "MEM: $totalCount"
            }
        }
    }

    private fun startVoiceCapture() {
        if (!PermissionManager.hasMicPermission(this)) {
            startActivity(Intent(this, SetupWizardActivity::class.java))
            return
        }
        val app = application as NovaApplication
        app.ttsManager.playWakeChime()
        novaOrb.setOrbState(NovaOrbView.OrbState.LISTENING)
        tvOrbStatus.text = "ACQUIRING // LISTENING..."
        voiceInputManager.startSingleShotListening(
            onPartial = { tvOrbStatus.text = it.uppercase() },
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
        val placeholderIdx = chatAdapter.addMessage(ChatMessage(role = "assistant", content = "Thinking...", sourceLabel = "// NOVA"))
        rvChat.scrollToPosition(placeholderIdx)
        novaOrb.setOrbState(NovaOrbView.OrbState.THINKING)
        tvOrbStatus.text = "PROCESSING // AI THINKING..."

        queryJob = lifecycleScope.launch {
            withContext(Dispatchers.IO) { app.dbHelper.insertMessage(userMsg) }
            val response = app.orchestrator.handleUserQuery(
                userQuery = query,
                history = historySnapshot,
                onStatusUpdate = { status -> runOnUiThread { tvOrbStatus.text = status.uppercase() } },
                onPartialUpdate = { partial ->
                    runOnUiThread {
                        chatAdapter.updateMessageAt(
                            placeholderIdx,
                            ChatMessage(role = "assistant", content = partial, sourceLabel = "// NOVA • LIVE")
                        )
                    }
                }
            )
            val finalMsg = ChatMessage(
                role = "assistant",
                content = response.text,
                sourceLabel = "// ${response.providerLabel.uppercase()}",
                photos = response.photos,
                isCorrupted = response.isCorrupted
            )
            chatAdapter.updateMessageAt(placeholderIdx, finalMsg)
            rvChat.scrollToPosition(placeholderIdx)
            if (!response.isCorrupted) {
                withContext(Dispatchers.IO) { app.dbHelper.insertMessage(finalMsg) }
                updateMemoryLine()
            }
            novaOrb.setOrbState(NovaOrbView.OrbState.IDLE)
            tvOrbStatus.text = "STANDBY // SAY OPENNOVA OR TAP ORB"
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
                startActivity(Intent(this, SetupWizardActivity::class.java))
                return
            }
            ContextCompat.startForegroundService(this, Intent(this, NovaWakeWordService::class.java).setAction(NovaWakeWordService.ACTION_START))
            prefs.wakeWordServiceEnabled = true
            Toast.makeText(this, "Listening strictly for \"OpenNova\" in background", Toast.LENGTH_SHORT).show()
        }
        rvChat.postDelayed({ refreshModeChips() }, 350L)
    }

    private fun refreshModeChips() {
        val quick = prefs.quickAnswerMode
        val visual = prefs.visualModeForced
        val cloud = prefs.cloudFirst
        val wakeActive = NovaWakeWordService.isRunning || prefs.wakeWordServiceEnabled

        styleDockIcon(ivDockQuick, tvDockQuick, quick, if (quick) "QCK" else "FULL")
        styleDockIcon(ivDockVisual, tvDockVisual, visual, if (visual) "ALL" else "VIS")
        styleDockIcon(ivDockRoute, tvDockRoute, cloud, if (cloud) "CLD" else "LOC")
        styleDockIcon(ivDockWake, tvDockWake, wakeActive, "WAKE")

        tvHudMode.text = if (quick) "QUICK" else "FULL"
        tvHudVisual.text = if (visual) "ALWAYS" else "AUTO"
        tvHudRoute.text = if (cloud) "CLOUD" else "LOCAL"
        pillTopRight.text = if (cloud) "CLOUD AI" else "LOCAL AI"
        tvHudWake.text = if (wakeActive) "ACTIVE" else "OFF"
        tvHudWake.setTextColor(ContextCompat.getColor(this, if (wakeActive) R.color.nova_emerald else R.color.text_secondary))
        pillTopLeft.setTextColor(ContextCompat.getColor(this, if (wakeActive) R.color.nova_emerald else R.color.text_secondary))
    }

    private fun styleDockIcon(icon: ImageView, label: TextView, active: Boolean, text: String) {
        label.text = text
        icon.setBackgroundResource(if (active) R.drawable.bg_glass_circle_on else R.drawable.bg_glass_circle_off)
        icon.setColorFilter(ContextCompat.getColor(this, if (active) R.color.nova_cyan_bright else R.color.text_secondary))
        label.setTextColor(ContextCompat.getColor(this, if (active) R.color.nova_cyan_bright else R.color.text_secondary))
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
        if (queryJob?.isActive != true) loadInitialChat()
        ContextCompat.registerReceiver(this, wakeReceiver, IntentFilter(NovaWakeWordService.ACTION_WAKE_TRIGGERED), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onPause() {
        NovaWakeWordService.isMainUiForeground = false
        voiceInputManager.stop()
        try { unregisterReceiver(wakeReceiver) } catch (_: Exception) {}
        super.onPause()
    }
}
