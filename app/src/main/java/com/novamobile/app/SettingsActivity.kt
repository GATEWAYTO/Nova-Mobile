package com.novamobile.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.novamobile.app.automation.SmtpEmailSender
import com.novamobile.app.data.PrefsManager
import com.novamobile.app.files.GeneratedFileParser
import com.novamobile.app.keys.ApiKeyImportDialog
import com.novamobile.app.voice.SarvamBulbulClient
import com.novamobile.app.voice.SherpaVoicePackOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.charset.StandardCharsets
import java.util.Locale

class SettingsActivity : AppCompatActivity() {

    private lateinit var prefs: PrefsManager
    private lateinit var tvKeysOverview: TextView
    private lateinit var tvKeyTestResults: TextView
    private lateinit var tvChatExportCount: TextView
    private lateinit var etLocalEndpoint: EditText
    private lateinit var etOllamaModel: EditText
    private lateinit var swCloudFirst: Switch
    private lateinit var swQuickAnswer: Switch
    private lateinit var swExtendedCtx: Switch
    private lateinit var swSpeakReplies: Switch
    private lateinit var swOnlineHinglishMic: Switch
    private lateinit var swAutoCloudAgent: Switch
    private lateinit var swBlindMode: Switch
    private lateinit var swConfirmSensitive: Switch

    // v2.1 Voice Engine & Priority Controls
    private lateinit var spVoicePriority: Spinner
    private lateinit var spSherpaVoicePack: Spinner
    private lateinit var pbSherpaDownload: ProgressBar
    private lateinit var tvSherpaStatus: TextView
    private lateinit var etSarvamApiKey: EditText
    private lateinit var spSarvamModel: Spinner
    private lateinit var spSarvamSpeaker: Spinner
    private lateinit var tvVoicePaceLabel: TextView
    private lateinit var sbVoicePace: SeekBar
    private lateinit var tvSarvamPitchLabel: TextView
    private lateinit var sbSarvamPitch: SeekBar
    private lateinit var tvSarvamLoudnessLabel: TextView
    private lateinit var sbSarvamLoudness: SeekBar
    private lateinit var tvSarvamStatus: TextView

    // Gmail SMTP Controls
    private lateinit var etGmailAddress: EditText
    private lateinit var etGmailAppPassword: EditText
    private lateinit var tvGmailSmtpStatus: TextView

    // v2.4 Assistive Audio, Encrypted PIN & Gemini Notebook Controls
    private lateinit var swAccessibilityAudioStream: Switch
    private lateinit var etUnlockPin: EditText
    private lateinit var tvUnlockPinStatus: TextView
    private lateinit var etGeminiNotebookName: EditText
    private lateinit var etGeminiDedicatedUrl: EditText
    private var pendingKeyEditText: EditText? = null

    private val priorityOptions = listOf(
        "LOCAL_FIRST" to "Local First (Default: Sherpa-ONNX Offline → Android TTS)",
        "CLOUD_SARVAM" to "Sarvam Bulbul Cloud (Auto Local Fallback)"
    )
    private val sarvamModels = listOf(
        SarvamBulbulClient.MODEL_V4_FLASH to "Bulbul v4 Flash (200+ Personas • Recommended)",
        SarvamBulbulClient.MODEL_V3 to "Bulbul v3 (Classic Named Speakers)"
    )
    private var currentSpeakerPairs: List<Pair<String, String>> = SarvamBulbulClient.V4_FLASH_SPEAKERS

    private val txtFilePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            try {
                val text = contentResolver.openInputStream(uri)?.use { it.readBytes().toString(StandardCharsets.UTF_8) }.orEmpty()
                pendingKeyEditText?.let { et ->
                    val merged = if (et.text.isBlank()) text else "${et.text}\n$text"
                    et.setText(merged); et.setSelection(merged.length)
                }
            } catch (e: Exception) { Toast.makeText(this, "Could not read file: ${e.message}", Toast.LENGTH_SHORT).show() }
        }
    }

    private val exportChatLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        val app = application as NovaApplication
        lifecycleScope.launch(Dispatchers.IO) {
            val allMsgs = app.dbHelper.getAllMessagesForExport()
            val formatted = GeneratedFileParser.formatChatExport(allMsgs)
            val res = app.fileStorageManager.writeTextToUri(uri, formatted)
            withContext(Dispatchers.Main) {
                if (res.isSuccess) {
                    Toast.makeText(this@SettingsActivity, "Exported ${allMsgs.size} messages to .txt", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(this@SettingsActivity, "Export failed: ${res.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        prefs = PrefsManager(this)
        val app = application as NovaApplication

        tvKeysOverview = findViewById(R.id.tvKeysOverview)
        tvKeyTestResults = findViewById(R.id.tvKeyTestResults)
        tvChatExportCount = findViewById(R.id.tvChatExportCount)
        etLocalEndpoint = findViewById(R.id.etLocalEndpoint)
        etOllamaModel = findViewById(R.id.etOllamaModel)
        swCloudFirst = findViewById(R.id.swCloudFirst)
        swQuickAnswer = findViewById(R.id.swQuickAnswer)
        swExtendedCtx = findViewById(R.id.swExtendedCtx)
        swSpeakReplies = findViewById(R.id.swSpeakReplies)
        swOnlineHinglishMic = findViewById(R.id.swOnlineHinglishMic)
        swAutoCloudAgent = findViewById(R.id.swAutoCloudAgent)
        swBlindMode = findViewById(R.id.swBlindMode)
        swConfirmSensitive = findViewById(R.id.swConfirmSensitive)

        spVoicePriority = findViewById(R.id.spVoicePriority)
        spSherpaVoicePack = findViewById(R.id.spSherpaVoicePack)
        pbSherpaDownload = findViewById(R.id.pbSherpaDownload)
        tvSherpaStatus = findViewById(R.id.tvSherpaStatus)
        etSarvamApiKey = findViewById(R.id.etSarvamApiKey)
        spSarvamModel = findViewById(R.id.spSarvamModel)
        spSarvamSpeaker = findViewById(R.id.spSarvamSpeaker)
        tvVoicePaceLabel = findViewById(R.id.tvVoicePaceLabel)
        sbVoicePace = findViewById(R.id.sbVoicePace)
        tvSarvamPitchLabel = findViewById(R.id.tvSarvamPitchLabel)
        sbSarvamPitch = findViewById(R.id.sbSarvamPitch)
        tvSarvamLoudnessLabel = findViewById(R.id.tvSarvamLoudnessLabel)
        sbSarvamLoudness = findViewById(R.id.sbSarvamLoudness)
        tvSarvamStatus = findViewById(R.id.tvSarvamStatus)

        etGmailAddress = findViewById(R.id.etGmailAddress)
        etGmailAppPassword = findViewById(R.id.etGmailAppPassword)
        tvGmailSmtpStatus = findViewById(R.id.tvGmailSmtpStatus)

        swAccessibilityAudioStream = findViewById(R.id.swAccessibilityAudioStream)
        etUnlockPin = findViewById(R.id.etUnlockPin)
        tvUnlockPinStatus = findViewById(R.id.tvUnlockPinStatus)
        etGeminiNotebookName = findViewById(R.id.etGeminiNotebookName)
        etGeminiDedicatedUrl = findViewById(R.id.etGeminiDedicatedUrl)

        swAccessibilityAudioStream.setOnCheckedChangeListener { _, checked ->
            prefs.useAccessibilityAudioStream = checked
        }
        findViewById<Button>(R.id.btnSaveUnlockPin).setOnClickListener {
            val digits = etUnlockPin.text.toString().filter { it.isDigit() }
            if (digits.length < 4) {
                Toast.makeText(this, "Enter at least 4 digits for PIN", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            app.apiKeyStore.unlockPin = digits
            etUnlockPin.setText("")
            tvUnlockPinStatus.text = "PIN Status: Encrypted & Saved (${digits.length} digits)"
            Toast.makeText(this, "PIN encrypted & saved in Android Keystore", Toast.LENGTH_SHORT).show()
        }
        findViewById<Button>(R.id.btnClearUnlockPin).setOnClickListener {
            app.apiKeyStore.clearUnlockPin()
            etUnlockPin.setText("")
            tvUnlockPinStatus.text = "PIN Status: Not saved"
            Toast.makeText(this, "Saved PIN cleared", Toast.LENGTH_SHORT).show()
        }
        findViewById<Button>(R.id.btnSaveGeminiNotebook).setOnClickListener {
            prefs.geminiNotebookName = etGeminiNotebookName.text.toString().trim().ifEmpty { "Nova Mobile" }
            prefs.geminiDedicatedUrl = etGeminiDedicatedUrl.text.toString().trim()
            Toast.makeText(this, "Saved Gemini Notebook: ${prefs.geminiNotebookName}", Toast.LENGTH_SHORT).show()
        }

        setupVoiceSpinnersAndSliders(app)
        loadSettings()

        findViewById<Button>(R.id.btnSettingsBack).setOnClickListener { finish() }
        findViewById<Button>(R.id.btnImportKeys).setOnClickListener {
            ApiKeyImportDialog.show(this, app.apiKeyStore,
                onPickTxtFileRequested = { targetEt -> pendingKeyEditText = targetEt; txtFilePicker.launch(arrayOf("text/plain", "text/*", "*/*")) },
                onImported = { tvKeysOverview.text = app.apiKeyStore.getSummaryText() }
            )
        }
        findViewById<Button>(R.id.btnTestAllKeys).setOnClickListener {
            tvKeyTestResults.text = "Testing all imported keys..."
            lifecycleScope.launch { tvKeyTestResults.text = app.cloudClient.testAllImportedKeys() }
        }
        findViewById<Button>(R.id.btnClearAllKeys).setOnClickListener {
            app.apiKeyStore.clearAll(); tvKeysOverview.text = app.apiKeyStore.getSummaryText(); tvKeyTestResults.text = ""
            Toast.makeText(this, "All stored API keys cleared", Toast.LENGTH_SHORT).show()
        }
        findViewById<Button>(R.id.btnSaveSettings).setOnClickListener {
            prefs.localEndpointUrl = etLocalEndpoint.text.toString().ifBlank { "http://127.0.0.1:8080" }
            prefs.ollamaModelName = etOllamaModel.text.toString().ifBlank { "qwen2.5:0.5b" }
            prefs.cloudFirst = swCloudFirst.isChecked
            prefs.quickAnswerMode = swQuickAnswer.isChecked
            prefs.extendedContext2048 = swExtendedCtx.isChecked
            prefs.speakReplies = swSpeakReplies.isChecked || swBlindMode.isChecked
            prefs.onlineHinglishMic = swOnlineHinglishMic.isChecked
            prefs.autoCloudAgentOverride = swAutoCloudAgent.isChecked
            prefs.blindAccessibleMode = swBlindMode.isChecked
            prefs.confirmSensitiveActions = swConfirmSensitive.isChecked
            saveVoicePrefs(app)
            Toast.makeText(this, "Settings saved", Toast.LENGTH_SHORT).show()
        }
        findViewById<Button>(R.id.btnUnloadLocalModel).setOnClickListener {
            app.localEngine.unloadModelNow()
            app.ttsManager.unloadOfflineTts()
            System.gc()
            Toast.makeText(this, "Local AI & Offline TTS unloaded — RAM released", Toast.LENGTH_SHORT).show()
        }
        val tvLocalServerStatus = findViewById<TextView>(R.id.tvLocalServerStatus)
        findViewById<Button>(R.id.btnTestLocalServer).setOnClickListener {
            tvLocalServerStatus.text = "Checking standalone JNI engine & local servers..."
            lifecycleScope.launch { tvLocalServerStatus.text = app.localEngine.checkServerStatus() }
        }

        // Offline Sherpa-ONNX Voice Pack Actions
        findViewById<Button>(R.id.btnDownloadSherpaPack).setOnClickListener {
            val pack = SherpaVoicePackOption.values()[spSherpaVoicePack.selectedItemPosition]
            prefs.selectedSherpaVoicePackId = pack.name
            pbSherpaDownload.progress = 0
            tvSherpaStatus.text = "Starting download: ${pack.folderName}..."
            lifecycleScope.launch {
                val res = app.ttsManager.sherpaEngine.getPackManager().downloadAndInstallPack(pack) { pct, msg ->
                    runOnUiThread {
                        pbSherpaDownload.progress = pct
                        tvSherpaStatus.text = msg
                    }
                }
                if (res.isSuccess) {
                    app.ttsManager.unloadOfflineTts()
                    refreshSherpaStatus(app)
                    Toast.makeText(this@SettingsActivity, "Offline voice ready: ${pack.folderName}", Toast.LENGTH_SHORT).show()
                } else {
                    tvSherpaStatus.text = "Download failed: ${res.exceptionOrNull()?.message}"
                }
            }
        }

        findViewById<Button>(R.id.btnTestLocalVoice).setOnClickListener {
            saveVoicePrefs(app)
            tvSherpaStatus.text = "Synthesizing local offline voice test..."
            lifecycleScope.launch {
                val sample = "नमस्ते! मैं नोवा मोबाइल हूँ। Your local offline voice is ready."
                val msg = app.ttsManager.testLocalVoice(sample)
                tvSherpaStatus.text = msg
            }
        }

        findViewById<Button>(R.id.btnDeleteSherpaPack).setOnClickListener {
            val pack = SherpaVoicePackOption.values()[spSherpaVoicePack.selectedItemPosition]
            app.ttsManager.unloadOfflineTts()
            val deleted = app.ttsManager.sherpaEngine.getPackManager().deletePack(pack)
            refreshSherpaStatus(app)
            Toast.makeText(this, if (deleted) "Deleted ${pack.folderName}" else "Pack not installed", Toast.LENGTH_SHORT).show()
        }

        // Optional Sarvam AI Bulbul Cloud Actions
        findViewById<Button>(R.id.btnSaveSarvam).setOnClickListener {
            saveVoicePrefs(app)
            refreshSarvamStatus(app)
            Toast.makeText(this, "Voice priority & Sarvam settings saved", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnTestSarvamVoice).setOnClickListener {
            saveVoicePrefs(app)
            tvSarvamStatus.text = "Testing Sarvam Bulbul cloud voice..."
            lifecycleScope.launch {
                val sample = "नमस्ते! आपका order confirm हो गया है। Nova Mobile is ready."
                tvSarvamStatus.text = app.ttsManager.testSarvamCloudVoice(sample)
            }
        }

        findViewById<Button>(R.id.btnClearSarvam).setOnClickListener {
            app.apiKeyStore.clearSarvamApiKey()
            etSarvamApiKey.setText("")
            prefs.voicePriorityMode = "LOCAL_FIRST"
            spVoicePriority.setSelection(0)
            refreshSarvamStatus(app)
            Toast.makeText(this, "Sarvam key cleared — Local First voice active", Toast.LENGTH_SHORT).show()
        }

        // Gmail SMTP Actions
        findViewById<Button>(R.id.btnSaveGmailSmtp).setOnClickListener {
            val addr = etGmailAddress.text.toString().trim()
            val pass = etGmailAppPassword.text.toString().replace(" ", "").trim()
            if (!addr.contains("@") || pass.length < 8) {
                Toast.makeText(this, "Enter a valid Gmail address and 16-char Google App Password.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            app.apiKeyStore.gmailAddress = addr
            app.apiKeyStore.gmailAppPassword = pass
            tvGmailSmtpStatus.text = "Encrypted & ready for background sending: $addr"
            Toast.makeText(this, "Gmail SMTP saved securely", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnTestGmailSmtp).setOnClickListener {
            val addr = app.apiKeyStore.gmailAddress.orEmpty()
            val pass = app.apiKeyStore.gmailAppPassword.orEmpty()
            if (addr.isBlank() || pass.isBlank()) {
                tvGmailSmtpStatus.text = "Save your Gmail address & App Password first."
                return@setOnClickListener
            }
            tvGmailSmtpStatus.text = "Sending test email to $addr..."
            lifecycleScope.launch {
                val res = SmtpEmailSender.sendGmail(
                    fromEmail = addr,
                    appPassword = pass,
                    toEmail = addr,
                    subject = "Nova Mobile v2.1 SMTP Test",
                    body = "Your Nova Mobile v2.1 automatic Gmail sender is connected and working!"
                )
                tvGmailSmtpStatus.text = if (res.isSuccess) {
                    "PASS: Test email sent to $addr!"
                } else {
                    "FAIL: ${res.exceptionOrNull()?.message}"
                }
            }
        }

        findViewById<Button>(R.id.btnClearGmailSmtp).setOnClickListener {
            app.apiKeyStore.clearGmailSmtp()
            etGmailAddress.setText("")
            etGmailAppPassword.setText("")
            tvGmailSmtpStatus.text = "Cleared. Emails will open Gmail app pre-filled."
            Toast.makeText(this, "Gmail SMTP credentials cleared", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnExportChatSaf).setOnClickListener {
            exportChatLauncher.launch(app.fileStorageManager.createTimestampedExportName())
        }
        findViewById<Button>(R.id.btnSaveChatDownloads).setOnClickListener {
            lifecycleScope.launch(Dispatchers.IO) {
                val allMsgs = app.dbHelper.getAllMessagesForExport()
                val text = GeneratedFileParser.formatChatExport(allMsgs)
                val saved = app.fileStorageManager.saveGeneratedFile(
                    app.fileStorageManager.createTimestampedExportName(), text
                )
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@SettingsActivity, "Saved ${saved.name} to ${saved.displayLocation}", Toast.LENGTH_LONG).show()
                    app.fileStorageManager.shareFile(saved)
                }
            }
        }
        findViewById<Button>(R.id.btnOpenWizard).setOnClickListener { startActivity(Intent(this, SetupWizardActivity::class.java)) }
    }

    private fun setupVoiceSpinnersAndSliders(app: NovaApplication) {
        spVoicePriority.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, priorityOptions.map { it.second }
        )
        spVoicePriority.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                prefs.voicePriorityMode = priorityOptions[pos].first
                refreshSarvamStatus(app)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        spSherpaVoicePack.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, SherpaVoicePackOption.values().map { it.displayName }
        )
        spSherpaVoicePack.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                prefs.selectedSherpaVoicePackId = SherpaVoicePackOption.values()[pos].name
                refreshSherpaStatus(app)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        spSarvamModel.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, sarvamModels.map { it.second }
        )
        spSarvamModel.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                val chosenModel = sarvamModels[pos].first
                prefs.sarvamModel = chosenModel
                populateSarvamSpeakers(chosenModel, prefs.sarvamSpeaker)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        sbVoicePace.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val v = 0.5f + (progress / 100f)
                tvVoicePaceLabel.text = String.format(Locale.US, "Speech Pace: %.2fx", v)
                if (fromUser) prefs.sarvamPace = v
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        sbSarvamPitch.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val v = (progress - 50) / 100f
                tvSarvamPitchLabel.text = String.format(Locale.US, "Sarvam Pitch: %+.2f", v)
                if (fromUser) prefs.sarvamPitch = v
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        sbSarvamLoudness.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val v = 0.5f + (progress / 100f)
                tvSarvamLoudnessLabel.text = String.format(Locale.US, "Sarvam Loudness: %.2f", v)
                if (fromUser) prefs.sarvamLoudness = v
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
    }

    private fun populateSarvamSpeakers(model: String, preferredSpeaker: String?) {
        currentSpeakerPairs = SarvamBulbulClient.speakersForModel(model)
        spSarvamSpeaker.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, currentSpeakerPairs.map { it.second }
        )
        val valid = SarvamBulbulClient.resolveValidSpeaker(model, preferredSpeaker)
        val idx = currentSpeakerPairs.indexOfFirst { it.first == valid }.coerceAtLeast(0)
        spSarvamSpeaker.setSelection(idx)
    }

    private fun saveVoicePrefs(app: NovaApplication) {
        prefs.voicePriorityMode = priorityOptions[spVoicePriority.selectedItemPosition].first
        prefs.selectedSherpaVoicePackId = SherpaVoicePackOption.values()[spSherpaVoicePack.selectedItemPosition].name
        val chosenModel = sarvamModels[spSarvamModel.selectedItemPosition].first
        prefs.sarvamModel = chosenModel
        val speakerIdx = spSarvamSpeaker.selectedItemPosition.coerceIn(0, currentSpeakerPairs.lastIndex)
        prefs.sarvamSpeaker = currentSpeakerPairs[speakerIdx].first
        prefs.sarvamPace = 0.5f + (sbVoicePace.progress / 100f)
        prefs.sarvamPitch = (sbSarvamPitch.progress - 50) / 100f
        prefs.sarvamLoudness = 0.5f + (sbSarvamLoudness.progress / 100f)
        val keyText = etSarvamApiKey.text.toString().trim()
        if (keyText.isNotEmpty()) {
            app.apiKeyStore.sarvamApiKey = keyText
        }
    }

    private fun refreshSherpaStatus(app: NovaApplication) {
        val pack = SherpaVoicePackOption.values()[spSherpaVoicePack.selectedItemPosition]
        val installed = app.ttsManager.sherpaEngine.getPackManager().findInstalledPackDir(pack)
        if (installed != null) {
            pbSherpaDownload.progress = 100
            tvSherpaStatus.text = "Installed & Ready (Offline Local Priority): ${pack.folderName}"
        } else {
            pbSherpaDownload.progress = 0
            tvSherpaStatus.text = "Not downloaded yet (${pack.approxSizeMb} MB, ${pack.minRamHint}). Android TTS used until downloaded."
        }
    }

    private fun refreshSarvamStatus(app: NovaApplication) {
        val hasKey = app.apiKeyStore.hasSarvamApiKey()
        val mode = prefs.voicePriorityMode
        tvSarvamStatus.text = when {
            mode == "LOCAL_FIRST" && hasKey -> "Key saved (Standby). Local Offline Voice has priority."
            mode == "LOCAL_FIRST" -> "Not configured. Local Offline Voice has priority."
            mode == "CLOUD_SARVAM" && hasKey -> "Active Cloud Priority: ${prefs.sarvamModel} (auto Local fallback)"
            else -> "Cloud mode selected, but no Sarvam key saved — using Local Voice."
        }
    }

    private fun loadSettings() {
        val app = application as NovaApplication
        tvKeysOverview.text = app.apiKeyStore.getSummaryText()
        etLocalEndpoint.setText(prefs.localEndpointUrl); etOllamaModel.setText(prefs.ollamaModelName)
        swCloudFirst.isChecked = prefs.cloudFirst
        swQuickAnswer.isChecked = prefs.quickAnswerMode
        swExtendedCtx.isChecked = prefs.extendedContext2048
        swSpeakReplies.isChecked = prefs.speakReplies
        swOnlineHinglishMic.isChecked = prefs.onlineHinglishMic
        swAutoCloudAgent.isChecked = prefs.autoCloudAgentOverride
        swBlindMode.isChecked = prefs.blindAccessibleMode
        swConfirmSensitive.isChecked = prefs.confirmSensitiveActions

        val prioIdx = priorityOptions.indexOfFirst { it.first == prefs.voicePriorityMode }.coerceAtLeast(0)
        spVoicePriority.setSelection(prioIdx)

        val packIdx = SherpaVoicePackOption.values().indexOfFirst { it.name == prefs.selectedSherpaVoicePackId }.coerceAtLeast(0)
        spSherpaVoicePack.setSelection(packIdx)

        etSarvamApiKey.setText(app.apiKeyStore.sarvamApiKey.orEmpty())
        val modelIdx = sarvamModels.indexOfFirst { it.first == prefs.sarvamModel }.coerceAtLeast(0)
        spSarvamModel.setSelection(modelIdx)
        populateSarvamSpeakers(sarvamModels[modelIdx].first, prefs.sarvamSpeaker)

        sbVoicePace.progress = ((prefs.sarvamPace - 0.5f) * 100f).toInt().coerceIn(0, 150)
        sbSarvamPitch.progress = ((prefs.sarvamPitch * 100f) + 50f).toInt().coerceIn(0, 100)
        sbSarvamLoudness.progress = ((prefs.sarvamLoudness - 0.5f) * 100f).toInt().coerceIn(0, 150)

        refreshSherpaStatus(app)
        refreshSarvamStatus(app)

        swAccessibilityAudioStream.isChecked = prefs.useAccessibilityAudioStream
        tvUnlockPinStatus.text = if (app.apiKeyStore.hasUnlockPin()) {
            "PIN Status: Encrypted & Saved (${app.apiKeyStore.unlockPin?.length ?: 0} digits)"
        } else {
            "PIN Status: Not saved"
        }
        etGeminiNotebookName.setText(prefs.geminiNotebookName)
        etGeminiDedicatedUrl.setText(prefs.geminiDedicatedUrl)

        etGmailAddress.setText(app.apiKeyStore.gmailAddress.orEmpty())
        etGmailAppPassword.setText(app.apiKeyStore.gmailAppPassword.orEmpty())
        tvGmailSmtpStatus.text = if (app.apiKeyStore.hasGmailSmtpConfig()) {
            "Encrypted & ready: ${app.apiKeyStore.gmailAddress}"
        } else {
            "Not configured (will open Gmail app pre-filled)"
        }
        lifecycleScope.launch(Dispatchers.IO) {
            val count = app.dbHelper.getTotalMessageCount()
            withContext(Dispatchers.Main) { tvChatExportCount.text = "Saved messages: $count (continuous memory)" }
        }
    }
}
