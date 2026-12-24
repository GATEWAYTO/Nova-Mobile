package com.novamobile.app

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.app.AlertDialog
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import android.graphics.BitmapFactory
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.novamobile.app.data.ChatMessage
import com.novamobile.app.data.PrefsManager
import com.novamobile.app.files.AttachedDocument
import com.novamobile.app.files.GeneratedFile
import com.novamobile.app.files.GeneratedFileParser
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
    private lateinit var attachmentBar: LinearLayout
    private lateinit var ivAttachmentThumb: ImageView
    private lateinit var tvAttachmentName: TextView
    private lateinit var btnRemoveAttachment: TextView

    private lateinit var ivDockQuick: ImageView
    private lateinit var tvDockQuick: TextView
    private lateinit var ivDockVisual: ImageView
    private lateinit var tvDockVisual: TextView
    private lateinit var ivDockRoute: ImageView
    private lateinit var tvDockRoute: TextView
    private lateinit var ivDockWake: ImageView
    private lateinit var tvDockWake: TextView

    private var queryJob: Job? = null
    private var pendingDocument: AttachedDocument? = null
    private var pendingSaveAsFile: GeneratedFile? = null

    private val documentPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) attachUri(uri)
    }

    private val saveAsLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri: Uri? ->
        val file = pendingSaveAsFile ?: return@registerForActivityResult
        pendingSaveAsFile = null
        if (uri == null) return@registerForActivityResult
        val app = application as NovaApplication
        lifecycleScope.launch(Dispatchers.IO) {
            val bytes = app.fileStorageManager.readFileBytes(file)
            val result = if (bytes != null) app.fileStorageManager.writeBytesToUri(uri, bytes)
            else Result.failure(IllegalStateException("Source file missing"))
            withContext(Dispatchers.Main) {
                if (result.isSuccess) {
                    Toast.makeText(this@MainActivity, "Saved ${file.name}", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this@MainActivity, "Save failed: ${result.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun attachUri(uri: Uri) {
        val app = application as NovaApplication
        tvOrbStatus.text = "READING ATTACHMENT..."
        lifecycleScope.launch {
            val res = app.documentReader.readDocument(uri)
            if (res.isSuccess) {
                val doc = res.getOrThrow()
                pendingDocument = doc
                attachmentBar.visibility = View.VISIBLE
                tvAttachmentName.text = doc.summaryChipText()
                if (doc.isImage && !doc.localImagePath.isNullOrBlank()) {
                    val thumb = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(doc.localImagePath) }
                    if (thumb != null) {
                        ivAttachmentThumb.setImageBitmap(thumb)
                        ivAttachmentThumb.visibility = View.VISIBLE
                    } else {
                        ivAttachmentThumb.visibility = View.GONE
                    }
                    tvOrbStatus.text = "IMAGE READY // ASK OR GENERATE PDF"
                } else {
                    ivAttachmentThumb.setImageDrawable(null)
                    ivAttachmentThumb.visibility = View.GONE
                    tvOrbStatus.text = "FILE READY // ASK A QUESTION OR TAP SEND"
                }
                if (doc.isScannedPdf && doc.base64Pdf == null) {
                    Toast.makeText(this@MainActivity, "Scanned PDF exceeds 8 MB inline limit; try a smaller PDF.", Toast.LENGTH_LONG).show()
                }
            } else {
                tvOrbStatus.text = "STANDBY // SAY WAKE UP OR UTH JAO"
                Toast.makeText(this@MainActivity, res.exceptionOrNull()?.message ?: "Could not read attachment", Toast.LENGTH_LONG).show()
            }
        }
    }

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
        attachmentBar = findViewById(R.id.attachmentBar)
        ivAttachmentThumb = findViewById(R.id.ivAttachmentThumb)
        tvAttachmentName = findViewById(R.id.tvAttachmentName)
        btnRemoveAttachment = findViewById(R.id.btnRemoveAttachment)

        ivDockQuick = findViewById(R.id.ivDockQuick)
        tvDockQuick = findViewById(R.id.tvDockQuick)
        ivDockVisual = findViewById(R.id.ivDockVisual)
        tvDockVisual = findViewById(R.id.tvDockVisual)
        ivDockRoute = findViewById(R.id.ivDockRoute)
        tvDockRoute = findViewById(R.id.tvDockRoute)
        ivDockWake = findViewById(R.id.ivDockWake)
        tvDockWake = findViewById(R.id.tvDockWake)

        val app = application as NovaApplication
        chatAdapter = ChatAdapter(
            onPhotoClick = { openPhotoViewer(it) },
            onSpeakClick = { msg -> app.ttsManager.speak(msg.content) },
            onCopyClick = { copyTextToClipboard(it) },
            onSaveMessageClick = { msg -> saveMessageAsFile(msg) },
            onSavePdfClick = { msg -> saveMessageAsPdf(msg) },
            onFileOpen = { file -> app.fileStorageManager.openFile(file) },
            onFileShare = { file -> app.fileStorageManager.shareFile(file) },
            onFileSaveAs = { file ->
                pendingSaveAsFile = file
                saveAsLauncher.launch(file.name)
            }
        )
        rvChat.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        rvChat.adapter = chatAdapter
    }

    private fun applyGlassCockpitChrome() {
        val d = resources.displayMetrics.density
        findViewById<LinearLayout>(R.id.cockpitOuterFrame).background = CockpitGlassDrawable(
            fillColor = Color.parseColor("#E602060C"),
            borderColor = Color.parseColor("#7338BDF8"),
            glowColor = Color.parseColor("#9BE7FF"),
            chamferPx = 18f * d, borderWidthPx = 1.2f * d,
            drawLightBars = true, drawCornerTicks = true
        )
        findViewById<LinearLayout>(R.id.clockBezel).background = CockpitGlassDrawable(
            fillColor = Color.parseColor("#D9061626"),
            borderColor = Color.parseColor("#A838BDF8"),
            glowColor = Color.parseColor("#E0F7FF"),
            chamferPx = 9f * d, borderWidthPx = 1.1f * d,
            drawLightBars = true, drawCornerTicks = false
        )
        findViewById<LinearLayout>(R.id.cardLeftHud).background = CockpitGlassDrawable(
            fillColor = Color.parseColor("#B805101C"),
            borderColor = Color.parseColor("#5C38BDF8"),
            glowColor = Color.parseColor("#9BE7FF"),
            chamferPx = 10f * d, borderWidthPx = 1f * d,
            drawLightBars = false, drawCornerTicks = true
        )
        findViewById<LinearLayout>(R.id.cardRightHud).background = CockpitGlassDrawable(
            fillColor = Color.parseColor("#B805101C"),
            borderColor = Color.parseColor("#5C38BDF8"),
            glowColor = Color.parseColor("#9BE7FF"),
            chamferPx = 10f * d, borderWidthPx = 1f * d,
            drawLightBars = false, drawCornerTicks = true
        )
        findViewById<LinearLayout>(R.id.bottomIconDock).background = CockpitGlassDrawable(
            fillColor = Color.parseColor("#CC040E18"),
            borderColor = Color.parseColor("#6638BDF8"),
            glowColor = Color.parseColor("#9BE7FF"),
            chamferPx = 12f * d, borderWidthPx = 1f * d,
            drawLightBars = true, drawCornerTicks = false
        )
        pillTopLeft.background = CockpitGlassDrawable(
            fillColor = Color.parseColor("#B305101B"),
            borderColor = Color.parseColor("#4D38BDF8"),
            glowColor = Color.parseColor("#38BDF8"),
            chamferPx = 7f * d, borderWidthPx = 1f * d,
            drawLightBars = false, drawCornerTicks = false
        )
        pillTopRight.background = CockpitGlassDrawable(
            fillColor = Color.parseColor("#B305101B"),
            borderColor = Color.parseColor("#4D38BDF8"),
            glowColor = Color.parseColor("#38BDF8"),
            chamferPx = 7f * d, borderWidthPx = 1f * d,
            drawLightBars = false, drawCornerTicks = false
        )
    }

    private fun setupListeners() {
        val app = application as NovaApplication
        findViewById<LinearLayout>(R.id.btnSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        findViewById<LinearLayout>(R.id.btnClearChat).setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Clear Chat Memory?")
                .setMessage("This will permanently erase all saved messages in your continuous Nova memory.")
                .setPositiveButton("Clear All") { _, _ ->
                    app.dbHelper.clearChatHistory()
                    chatAdapter.clear()
                    app.ttsManager.stopSpeaking()
                    updateMemoryLine()
                    Toast.makeText(this, "Chat history cleared", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
        findViewById<LinearLayout>(R.id.chipQuickMode).setOnClickListener {
            prefs.quickAnswerMode = !prefs.quickAnswerMode; refreshModeChips()
        }
        findViewById<LinearLayout>(R.id.chipVisualMode).setOnClickListener {
            prefs.visualModeForced = !prefs.visualModeForced; refreshModeChips()
        }
        findViewById<LinearLayout>(R.id.chipCloudFirst).setOnClickListener {
            prefs.cloudFirst = !prefs.cloudFirst; refreshModeChips()
        }
        pillTopRight.setOnClickListener {
            prefs.cloudFirst = !prefs.cloudFirst; refreshModeChips()
        }
        findViewById<LinearLayout>(R.id.chipWakeService).setOnClickListener { toggleWakeWordService() }
        pillTopLeft.setOnClickListener { toggleWakeWordService() }
        novaOrb.setOnClickListener { app.ttsManager.stopSpeaking(); startVoiceCapture() }
        findViewById<LinearLayout>(R.id.btnMic).setOnClickListener {
            app.ttsManager.stopSpeaking(); startVoiceCapture()
        }
        findViewById<ImageButton>(R.id.btnAttach).setOnClickListener {
            documentPicker.launch(arrayOf("image/*", "application/pdf", "text/*", "*/*"))
        }
        // Enable pasting pictures directly from clipboard / Gboard into the text message box
        ViewCompat.setOnReceiveContentListener(etPrompt, arrayOf("image/*")) { _, payload ->
            val split = payload.partition { item -> item.uri != null }
            val uriContent = split.first
            val remaining = split.second
            if (uriContent != null && uriContent.clip.itemCount > 0) {
                val pastedUri = uriContent.clip.getItemAt(0).uri
                if (pastedUri != null) {
                    attachUri(pastedUri)
                    Toast.makeText(this, "Picture pasted from clipboard", Toast.LENGTH_SHORT).show()
                }
            }
            remaining
        }
        btnRemoveAttachment.setOnClickListener { clearPendingAttachment() }

        findViewById<ImageButton>(R.id.btnDictateMic).setOnClickListener {
            app.ttsManager.stopSpeaking()
            startDictateIntoBox()
        }
        findViewById<ImageButton>(R.id.btnLiveTalk).setOnClickListener {
            app.ttsManager.stopSpeaking()
            if (!PermissionManager.hasMicPermission(this)) {
                startActivity(Intent(this, SetupWizardActivity::class.java))
            } else {
                startActivity(Intent(this, LiveTalkActivity::class.java))
            }
        }
        findViewById<ImageButton>(R.id.btnSend).setOnClickListener { handleSendAction() }
        etPrompt.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) { handleSendAction(); true } else false
        }
        app.ttsManager.setSpeakingListener { speaking ->
            runOnUiThread {
                novaOrb.setOrbState(if (speaking) NovaOrbView.OrbState.SPEAKING else NovaOrbView.OrbState.IDLE)
                tvOrbStatus.text = if (speaking) "TRANSMITTING // SPEAKING" else "STANDBY // SAY WAKE UP OR UTH JAO"
            }
        }
    }

    private fun handleSendAction() {
        val raw = etPrompt.text.toString().trim()
        val doc = pendingDocument
        if (raw.isEmpty() && doc == null) return
        val promptToSend = if (raw.isNotEmpty()) raw else "Explain this file clearly with key points."
        etPrompt.setText("")
        clearPendingAttachment()
        submitPrompt(promptToSend, doc)
    }

    private fun clearPendingAttachment() {
        pendingDocument = null
        attachmentBar.visibility = View.GONE
        ivAttachmentThumb.setImageDrawable(null)
        ivAttachmentThumb.visibility = View.GONE
        tvAttachmentName.text = ""
    }

    private fun copyTextToClipboard(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("Nova Message", text))
        Toast.makeText(this, "Copied to clipboard", Toast.LENGTH_SHORT).show()
    }

    private fun saveMessageAsFile(msg: ChatMessage) {
        val app = application as NovaApplication
        lifecycleScope.launch(Dispatchers.IO) {
            val extracted = GeneratedFileParser.extractFiles(msg.content, "", forceSaveAsFile = false)
            val saved = if (extracted.isNotEmpty()) {
                val first = extracted.first()
                app.fileStorageManager.saveGeneratedFile(first.fileName, first.content)
            } else {
                app.fileStorageManager.saveGeneratedFile("nova_reply_${msg.timestamp % 100000}.txt", msg.content + "\n")
            }
            withContext(Dispatchers.Main) {
                pendingSaveAsFile = saved
                Toast.makeText(this@MainActivity, "Saved ${saved.name} (${saved.displayLocation})", Toast.LENGTH_SHORT).show()
                saveAsLauncher.launch(saved.name)
            }
        }
    }

    private fun saveMessageAsPdf(msg: ChatMessage) {
        val app = application as NovaApplication
        Toast.makeText(this, "Building PDF...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val res = app.pdfGenerator.generatePdfBytes(
                title = "Nova Mobile Report",
                bodyText = msg.content,
                localImagePaths = emptyList(),
                webPhotos = msg.photos
            )
            if (res.isSuccess) {
                val saved = withContext(Dispatchers.IO) {
                    app.fileStorageManager.saveBinaryFile("nova_reply_${msg.timestamp % 100000}.pdf", res.getOrThrow())
                }
                pendingSaveAsFile = saved
                Toast.makeText(this@MainActivity, "PDF ready: ${saved.name} (${saved.displayLocation})", Toast.LENGTH_LONG).show()
                app.fileStorageManager.openFile(saved)
            } else {
                Toast.makeText(this@MainActivity, "PDF error: ${res.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show()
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
            withContext(Dispatchers.Main) { tvMemoryCount.text = "MEM: $totalCount" }
        }
    }

    private fun startDictateIntoBox() {
        if (!PermissionManager.hasMicPermission(this)) {
            startActivity(Intent(this, SetupWizardActivity::class.java)); return
        }
        val app = application as NovaApplication
        app.ttsManager.playWakeChime()
        novaOrb.setOrbState(NovaOrbView.OrbState.LISTENING)
        tvOrbStatus.text = "DICTATING INTO CHAT BOX..."
        voiceInputManager.startSingleShotListening(
            onPartial = { partial ->
                etPrompt.setText(partial)
                etPrompt.setSelection(partial.length)
            },
            onAmplitude = { novaOrb.setAmplitude(it) },
            onResult = { finalText ->
                novaOrb.setAmplitude(0f)
                novaOrb.setOrbState(NovaOrbView.OrbState.IDLE)
                val existing = etPrompt.text.toString().trim()
                val merged = if (existing.isEmpty() || finalText.startsWith(existing, true)) finalText else "$existing $finalText"
                etPrompt.setText(merged)
                etPrompt.setSelection(merged.length)
                etPrompt.requestFocus()
                tvOrbStatus.text = "DICTATED // EDIT OR TAP SEND"
            },
            onError = { err ->
                novaOrb.setAmplitude(0f)
                novaOrb.setOrbState(NovaOrbView.OrbState.IDLE)
                tvOrbStatus.text = err
            }
        )
    }

    private fun startVoiceCapture() {
        if (!PermissionManager.hasMicPermission(this)) {
            startActivity(Intent(this, SetupWizardActivity::class.java)); return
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

    private fun submitPrompt(query: String, attachedDoc: AttachedDocument? = null) {
        val app = application as NovaApplication
        queryJob?.cancel()
        val displayUserText = if (attachedDoc != null) "${attachedDoc.summaryChipText()}\n$query" else query
        val userMsg = ChatMessage(role = "user", content = displayUserText)
        val historySnapshot = chatAdapter.getHistorySnapshot()
        chatAdapter.addMessage(userMsg)
        val placeholderIdx = chatAdapter.addMessage(ChatMessage(role = "assistant", content = "Thinking...", sourceLabel = "// NOVA"))
        rvChat.scrollToPosition(placeholderIdx)
        novaOrb.setOrbState(NovaOrbView.OrbState.THINKING)
        tvOrbStatus.text = if (attachedDoc != null) "ANALYZING FILE..." else "PROCESSING // AI THINKING..."

        queryJob = lifecycleScope.launch {
            withContext(Dispatchers.IO) { app.dbHelper.insertMessage(userMsg) }
            val response = app.orchestrator.handleUserQuery(
                userQuery = query,
                history = historySnapshot,
                attachedDoc = attachedDoc,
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
                files = response.files,
                isCorrupted = response.isCorrupted
            )
            chatAdapter.updateMessageAt(placeholderIdx, finalMsg)
            rvChat.scrollToPosition(placeholderIdx)
            if (!response.isCorrupted) {
                withContext(Dispatchers.IO) { app.dbHelper.insertMessage(finalMsg) }
                updateMemoryLine()
            }
            novaOrb.setOrbState(NovaOrbView.OrbState.IDLE)
            tvOrbStatus.text = "STANDBY // SAY WAKE UP OR UTH JAO"
            val shouldSpeak = prefs.speakReplies || prefs.blindAccessibleMode
            if (shouldSpeak && response.text.isNotBlank() && response.files.isEmpty()) {
                app.ttsManager.speak(response.text)
            } else if (shouldSpeak && response.files.isNotEmpty()) {
                app.ttsManager.speak("File ready: ${response.files.joinToString(", ") { it.name }}")
            }
        }
    }

    private fun toggleWakeWordService() {
        if (NovaWakeWordService.isRunning) {
            startService(Intent(this, NovaWakeWordService::class.java).setAction(NovaWakeWordService.ACTION_STOP))
            prefs.wakeWordServiceEnabled = false
            Toast.makeText(this, "Background Wake Up / Uth Jao listener stopped", Toast.LENGTH_SHORT).show()
        } else {
            if (VoskModelDownloader(this).findInstalledModelDir() == null) {
                Toast.makeText(this, "Install an offline Vosk model in Setup Wizard first.", Toast.LENGTH_LONG).show()
                startActivity(Intent(this, SetupWizardActivity::class.java)); return
            }
            ContextCompat.startForegroundService(this, Intent(this, NovaWakeWordService::class.java).setAction(NovaWakeWordService.ACTION_START))
            prefs.wakeWordServiceEnabled = true
            Toast.makeText(this, "Listening for \"Wake Up\" / \"Uth Jao\" in background", Toast.LENGTH_SHORT).show()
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
