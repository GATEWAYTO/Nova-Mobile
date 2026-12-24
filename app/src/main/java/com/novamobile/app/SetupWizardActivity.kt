package com.novamobile.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.novamobile.app.data.LocalAiModelOption
import com.novamobile.app.data.ModelDownloadManager
import com.novamobile.app.data.PrefsManager
import com.novamobile.app.keys.ApiKeyImportDialog
import com.novamobile.app.ui.PermissionManager
import com.novamobile.app.ui.SystemMonitor
import com.novamobile.app.voice.MicLevelTester
import com.novamobile.app.voice.SherpaVoicePackOption
import com.novamobile.app.voice.VoskModelDownloader
import com.novamobile.app.voice.VoskModelOption
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.nio.charset.StandardCharsets

class SetupWizardActivity : AppCompatActivity() {

    private lateinit var prefs: PrefsManager
    private lateinit var modelDownloader: ModelDownloadManager
    private lateinit var voskDownloader: VoskModelDownloader
    private lateinit var micTester: MicLevelTester
    private lateinit var systemMonitor: SystemMonitor

    private lateinit var tvWizardRamBanner: TextView
    private lateinit var cbOptionalPhoneContacts: CheckBox
    private lateinit var cbOptionalAccessibility: CheckBox
    private lateinit var tvPermMic: TextView
    private lateinit var tvPermNotif: TextView
    private lateinit var tvPermOverlay: TextView
    private lateinit var tvPermBattery: TextView
    private lateinit var tvPermAccessibility: TextView
    private lateinit var spLocalAiModel: Spinner
    private lateinit var pbModelDownload: ProgressBar
    private lateinit var tvModelStatus: TextView
    private lateinit var btnDownloadModel: Button
    private lateinit var spVoskModel: Spinner
    private lateinit var pbVoskDownload: ProgressBar
    private lateinit var tvVoskStatus: TextView
    private lateinit var btnDownloadVosk: Button
    private lateinit var pbMicLevel: ProgressBar
    private lateinit var btnTestMic: Button
    private lateinit var tvMicStatus: TextView
    private lateinit var spWizardSherpaVoice: Spinner
    private lateinit var pbWizardSherpaDownload: ProgressBar
    private lateinit var tvWizardSherpaStatus: TextView
    private lateinit var btnWizardDownloadSherpa: Button
    private lateinit var btnWizardTestSherpa: Button
    private lateinit var tvWizardKeysSummary: TextView
    private lateinit var btnFinishWizard: Button

    private var permissionChainActive = false
    private var requestedOverlayInChain = false
    private var requestedBatteryInChain = false
    private var requestedAccessibilityInChain = false
    private var modelDownloadJob: Job? = null
    private var voskDownloadJob: Job? = null
    private var sherpaDownloadJob: Job? = null
    private var pendingKeyEditText: EditText? = null

    private val localModelOptions = LocalAiModelOption.values()
    private val voskModelOptions = VoskModelOption.values()
    private val sherpaVoiceOptions = SherpaVoicePackOption.values()

    private val runtimePermLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        refreshPermissionChecks()
        if (permissionChainActive) advanceSpecialPermissionChain()
    }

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_setup_wizard)
        prefs = PrefsManager(this); modelDownloader = ModelDownloadManager(this)
        voskDownloader = VoskModelDownloader(this); micTester = MicLevelTester(this); systemMonitor = SystemMonitor(this)
        bindViews(); setupDropdowns(); setupListeners(); refreshAllStatuses()
    }

    private fun bindViews() {
        tvWizardRamBanner = findViewById(R.id.tvWizardRamBanner)
        cbOptionalPhoneContacts = findViewById(R.id.cbOptionalPhoneContacts)
        cbOptionalAccessibility = findViewById(R.id.cbOptionalAccessibility)
        tvPermMic = findViewById(R.id.tvPermMic); tvPermNotif = findViewById(R.id.tvPermNotif)
        tvPermOverlay = findViewById(R.id.tvPermOverlay); tvPermBattery = findViewById(R.id.tvPermBattery)
        tvPermAccessibility = findViewById(R.id.tvPermAccessibility)
        spLocalAiModel = findViewById(R.id.spLocalAiModel)
        pbModelDownload = findViewById(R.id.pbModelDownload); tvModelStatus = findViewById(R.id.tvModelStatus); btnDownloadModel = findViewById(R.id.btnDownloadModel)
        spVoskModel = findViewById(R.id.spVoskModel)
        pbVoskDownload = findViewById(R.id.pbVoskDownload); tvVoskStatus = findViewById(R.id.tvVoskStatus); btnDownloadVosk = findViewById(R.id.btnDownloadVosk)
        pbMicLevel = findViewById(R.id.pbMicLevel); btnTestMic = findViewById(R.id.btnTestMic); tvMicStatus = findViewById(R.id.tvMicStatus)
        spWizardSherpaVoice = findViewById(R.id.spWizardSherpaVoice)
        pbWizardSherpaDownload = findViewById(R.id.pbWizardSherpaDownload)
        tvWizardSherpaStatus = findViewById(R.id.tvWizardSherpaStatus)
        btnWizardDownloadSherpa = findViewById(R.id.btnWizardDownloadSherpa)
        btnWizardTestSherpa = findViewById(R.id.btnWizardTestSherpa)
        tvWizardKeysSummary = findViewById(R.id.tvWizardKeysSummary); btnFinishWizard = findViewById(R.id.btnFinishWizard)
    }

    private fun setupDropdowns() {
        val modelLabels = localModelOptions.map { it.displayName }
        val modelAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, modelLabels)
        modelAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spLocalAiModel.adapter = modelAdapter
        val savedModelIdx = localModelOptions.indexOfFirst { it.name == prefs.selectedLocalModelId }.coerceAtLeast(0)
        spLocalAiModel.setSelection(savedModelIdx)

        spLocalAiModel.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val selected = localModelOptions[position]
                prefs.selectedLocalModelId = selected.name
                if (modelDownloader.isModelInstalled(selected)) {
                    prefs.installedGgufPath = modelDownloader.getModelFile(selected).absolutePath
                    pbModelDownload.progress = 100
                    tvModelStatus.text = "Active & installed: ${selected.fileName}"
                    btnDownloadModel.text = "Use Installed Model"
                } else {
                    pbModelDownload.progress = 0
                    tvModelStatus.text = "Not downloaded yet (${selected.approxSizeMb} MB, rec. ${selected.minRamGb} GB+ RAM)."
                    btnDownloadModel.text = "Download Selected Model"
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        val voskLabels = voskModelOptions.map { it.displayName }
        val voskAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, voskLabels)
        voskAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spVoskModel.adapter = voskAdapter
        val savedVoskIdx = voskModelOptions.indexOfFirst { it.name == prefs.selectedVoskModelId }.coerceAtLeast(0)
        spVoskModel.setSelection(savedVoskIdx)
        spVoskModel.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                prefs.selectedVoskModelId = voskModelOptions[position].name
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        val sherpaAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, sherpaVoiceOptions.map { it.displayName })
        sherpaAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spWizardSherpaVoice.adapter = sherpaAdapter
        val savedSherpaIdx = sherpaVoiceOptions.indexOfFirst { it.name == prefs.selectedSherpaVoicePackId }.coerceAtLeast(0)
        spWizardSherpaVoice.setSelection(savedSherpaIdx)
        spWizardSherpaVoice.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val chosen = sherpaVoiceOptions[position]
                prefs.selectedSherpaVoicePackId = chosen.name
                refreshWizardSherpaStatus(chosen)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun refreshWizardSherpaStatus(option: SherpaVoicePackOption) {
        val app = application as NovaApplication
        val installed = app.ttsManager.sherpaEngine.getPackManager().findInstalledPackDir(option)
        if (installed != null) {
            pbWizardSherpaDownload.progress = 100
            tvWizardSherpaStatus.text = "Installed & Verified: ${option.folderName}"
            btnWizardDownloadSherpa.text = "Voice Ready"
        } else {
            pbWizardSherpaDownload.progress = 0
            tvWizardSherpaStatus.text = "Not downloaded yet (${option.approxSizeMb} MB, ${option.minRamHint})."
            btnWizardDownloadSherpa.text = "Download Voice"
        }
    }

    private fun setupListeners() {
        val app = application as NovaApplication
        findViewById<Button>(R.id.btnGrantAllPermissions).setOnClickListener {
            permissionChainActive = true; requestedOverlayInChain = false; requestedBatteryInChain = false; requestedAccessibilityInChain = false
            runtimePermLauncher.launch(PermissionManager.buildRuntimePermissionsArray(cbOptionalPhoneContacts.isChecked))
        }

        btnDownloadModel.setOnClickListener {
            val selected = localModelOptions[spLocalAiModel.selectedItemPosition.coerceIn(localModelOptions.indices)]
            if (modelDownloadJob?.isActive == true) {
                modelDownloadJob?.cancel(); btnDownloadModel.text = "Download Selected Model"; tvModelStatus.text = "Download paused (.part saved)."; return@setOnClickListener
            }
            if (modelDownloader.isModelInstalled(selected)) {
                prefs.installedGgufPath = modelDownloader.getModelFile(selected).absolutePath
                app.localEngine.unloadModelNow()
                tvModelStatus.text = "Switched active local AI to ${selected.fileName}"
                Toast.makeText(this, "Active model: ${selected.fileName}", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            btnDownloadModel.text = "Cancel Download"
            modelDownloadJob = lifecycleScope.launch {
                val res = modelDownloader.downloadModel(selected) { pct, dlMb, totalMb ->
                    runOnUiThread { pbModelDownload.progress = pct; tvModelStatus.text = String.format("Downloading: %.1f / %.1f MB (%d%%)", dlMb, totalMb, pct) }
                }
                btnDownloadModel.text = "Download / Use Model"
                if (res.isSuccess) {
                    app.localEngine.unloadModelNow()
                    tvModelStatus.text = "Installed: ${res.getOrNull()?.name}. Running Ping self-test..."
                    tvModelStatus.text = "${app.localEngine.runPingSelfTest()}\n${systemMonitor.formatRamLine()}"
                } else tvModelStatus.text = "Download error: ${res.exceptionOrNull()?.message}"
            }
        }

        findViewById<Button>(R.id.btnSelfTestModel).setOnClickListener {
            tvModelStatus.text = "Running Ping -> OK self-test..."
            lifecycleScope.launch { tvModelStatus.text = "${app.localEngine.runPingSelfTest()}\n${systemMonitor.formatRamLine()}" }
        }

        btnDownloadVosk.setOnClickListener {
            if (voskDownloadJob?.isActive == true) {
                voskDownloadJob?.cancel(); btnDownloadVosk.text = "Install Selected Offline Vosk Model"; tvVoskStatus.text = "Cancelled."; return@setOnClickListener
            }
            val selected = voskModelOptions[spVoskModel.selectedItemPosition.coerceIn(voskModelOptions.indices)]
            btnDownloadVosk.text = "Cancel Vosk Download"
            voskDownloadJob = lifecycleScope.launch {
                val res = voskDownloader.downloadAndExtract(selected) { pct, msg -> runOnUiThread { pbVoskDownload.progress = pct; tvVoskStatus.text = msg } }
                btnDownloadVosk.text = "Install Selected Offline Vosk Model"
                tvVoskStatus.text = if (res.isSuccess) "Ready offline: ${res.getOrNull()?.name}" else "Vosk error: ${res.exceptionOrNull()?.message}"
            }
        }

        btnTestMic.setOnClickListener {
            if (micTester.isRunning()) {
                micTester.stop(); btnTestMic.text = "Start Mic Test"; pbMicLevel.progress = 0; tvMicStatus.text = "Mic test stopped."
            } else {
                btnTestMic.text = "Stop Mic Test"; tvMicStatus.text = "Speak now — verifying 16 kHz capture..."
                micTester.start(lifecycleScope,
                    onLevel = { pct, _ -> pbMicLevel.progress = pct; if (pct > 15) tvMicStatus.text = "Mic confirmed active! Level: $pct%" },
                    onError = { err -> btnTestMic.text = "Start Mic Test"; tvMicStatus.text = err }
                )
            }
        }

        btnWizardDownloadSherpa.setOnClickListener {
            val selected = sherpaVoiceOptions[spWizardSherpaVoice.selectedItemPosition.coerceIn(sherpaVoiceOptions.indices)]
            if (sherpaDownloadJob?.isActive == true) {
                sherpaDownloadJob?.cancel()
                btnWizardDownloadSherpa.text = "Download Voice"
                tvWizardSherpaStatus.text = "Voice download cancelled."
                return@setOnClickListener
            }
            prefs.selectedSherpaVoicePackId = selected.name
            btnWizardDownloadSherpa.text = "Cancel"
            pbWizardSherpaDownload.progress = 0
            tvWizardSherpaStatus.text = "Starting download: ${selected.folderName}..."
            sherpaDownloadJob = lifecycleScope.launch {
                val res = app.ttsManager.sherpaEngine.getPackManager().downloadAndInstallPack(selected) { pct, msg ->
                    runOnUiThread {
                        pbWizardSherpaDownload.progress = pct
                        tvWizardSherpaStatus.text = msg
                    }
                }
                if (res.isSuccess) {
                    app.ttsManager.unloadOfflineTts()
                    refreshWizardSherpaStatus(selected)
                    Toast.makeText(this@SetupWizardActivity, "Offline Hindi voice verified & ready!", Toast.LENGTH_SHORT).show()
                } else {
                    btnWizardDownloadSherpa.text = "Download Voice"
                    tvWizardSherpaStatus.text = "Voice download failed: ${res.exceptionOrNull()?.message}"
                }
            }
        }

        btnWizardTestSherpa.setOnClickListener {
            val selected = sherpaVoiceOptions[spWizardSherpaVoice.selectedItemPosition.coerceIn(sherpaVoiceOptions.indices)]
            prefs.selectedSherpaVoicePackId = selected.name
            tvWizardSherpaStatus.text = "Testing offline neural voice..."
            lifecycleScope.launch {
                val msg = app.ttsManager.testLocalVoice("नमस्ते! मैं नोवा मोबाइल हूँ। Your offline voice is working.")
                tvWizardSherpaStatus.text = msg
            }
        }

        findViewById<Button>(R.id.btnWizardImportKeys).setOnClickListener {
            ApiKeyImportDialog.show(this, app.apiKeyStore,
                onPickTxtFileRequested = { targetEt -> pendingKeyEditText = targetEt; txtFilePicker.launch(arrayOf("text/plain", "text/*", "*/*")) },
                onImported = { tvWizardKeysSummary.text = app.apiKeyStore.getSummaryText() }
            )
        }

        btnFinishWizard.setOnClickListener {
            if (!PermissionManager.hasCorePermissions(this)) {
                Toast.makeText(this, "Tap GRANT ALL PERMISSIONS first (Mic & Notifications required).", Toast.LENGTH_LONG).show(); return@setOnClickListener
            }
            micTester.stop(); prefs.isSetupComplete = true
            startActivity(Intent(this, MainActivity::class.java)); finish()
        }
    }

    private fun advanceSpecialPermissionChain() {
        if (!PermissionManager.hasOverlayPermission(this) && !requestedOverlayInChain) {
            requestedOverlayInChain = true
            Toast.makeText(this, "Enable 'Display over other apps' for Nova Pop-Up, then press Back", Toast.LENGTH_LONG).show()
            try { startActivity(PermissionManager.overlaySettingsIntent(this)); return } catch (_: Exception) {}
        }
        if (!PermissionManager.hasBatteryOptimizationExemption(this) && !requestedBatteryInChain) {
            requestedBatteryInChain = true
            try { startActivity(PermissionManager.batteryOptimizationIntent(this)); return } catch (_: Exception) {}
        }
        if (cbOptionalAccessibility.isChecked && !PermissionManager.hasAccessibilityPermission(this) && !prefs.accessibilityEnabledOnce && !requestedAccessibilityInChain) {
            requestedAccessibilityInChain = true
            Toast.makeText(this, "Enable 'Nova Hands-Free Automation' in Accessibility, then press Back", Toast.LENGTH_LONG).show()
            try { startActivity(PermissionManager.accessibilitySettingsIntent()); return } catch (_: Exception) {}
        }
        permissionChainActive = false; refreshPermissionChecks()
    }

    private fun refreshAllStatuses() {
        val app = application as NovaApplication
        tvWizardRamBanner.text = systemMonitor.formatRamLine()
        refreshPermissionChecks()
        val selectedModel = localModelOptions[spLocalAiModel.selectedItemPosition.coerceIn(localModelOptions.indices)]
        if (modelDownloader.isModelInstalled(selectedModel)) {
            pbModelDownload.progress = 100; tvModelStatus.text = "Active & installed: ${selectedModel.fileName}"
        } else tvModelStatus.text = "Not downloaded yet (${selectedModel.approxSizeMb} MB)."
        val installedVosk = voskDownloader.findInstalledModelDir()
        if (installedVosk != null) { pbVoskDownload.progress = 100; tvVoskStatus.text = "Installed offline: ${installedVosk.name}" }
        else tvVoskStatus.text = "No offline Vosk model installed yet."
        refreshWizardSherpaStatus(sherpaVoiceOptions[spWizardSherpaVoice.selectedItemPosition.coerceIn(sherpaVoiceOptions.indices)])
        tvWizardKeysSummary.text = app.apiKeyStore.getSummaryText()
    }

    private fun refreshPermissionChecks() {
        val mic = PermissionManager.hasMicPermission(this); val notif = PermissionManager.hasNotificationPermission(this)
        setPermLine(tvPermMic, mic, "Microphone (Required)")
        setPermLine(tvPermNotif, notif, "Notifications (Required)")
        setPermLine(tvPermOverlay, PermissionManager.hasOverlayPermission(this), "Display Over Other Apps (Floating Pop-Up)")
        setPermLine(tvPermBattery, PermissionManager.hasBatteryOptimizationExemption(this), "Ignore Battery Optimizations (Background Wake Up / Uth Jao)")
        setPermLine(tvPermAccessibility, PermissionManager.hasAccessibilityPermission(this), "Accessibility Service (Optional / Screen Vision)")
        btnFinishWizard.isEnabled = mic && notif; btnFinishWizard.alpha = if (mic && notif) 1.0f else 0.45f
    }

    private fun setPermLine(tv: TextView, granted: Boolean, label: String) {
        tv.text = if (granted) "✓  $label" else "✕  $label"
        tv.setTextColor(ContextCompat.getColor(this, if (granted) R.color.nova_emerald else R.color.nova_red))
    }

    override fun onResume() {
        super.onResume()
        tvWizardRamBanner.text = systemMonitor.formatRamLine()
        refreshPermissionChecks()
        if (permissionChainActive) advanceSpecialPermissionChain()
    }

    override fun onDestroy() { micTester.stop(); super.onDestroy() }
}
