package com.novamobile.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.novamobile.app.data.ModelDownloadManager
import com.novamobile.app.data.PrefsManager
import com.novamobile.app.keys.ApiKeyImportDialog
import com.novamobile.app.ui.PermissionManager
import com.novamobile.app.ui.SystemMonitor
import com.novamobile.app.voice.MicLevelTester
import com.novamobile.app.voice.VoskModelDownloader
import com.novamobile.app.voice.VoskModelOption
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.nio.charset.StandardCharsets

/**
 * Mandatory First-Launch Permission & Offline Model Setup Wizard.
 * Features a one-tap "Grant All Permissions" guided chain that automatically advances
 * through Special Permissions onResume() until all selected permissions are checked.
 */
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

    private lateinit var pbModelDownload: ProgressBar
    private lateinit var tvModelStatus: TextView
    private lateinit var btnDownloadModel: Button

    private lateinit var rbVoskEnIn: RadioButton
    private lateinit var rbVoskHi: RadioButton
    private lateinit var pbVoskDownload: ProgressBar
    private lateinit var tvVoskStatus: TextView
    private lateinit var btnDownloadVosk: Button

    private lateinit var pbMicLevel: ProgressBar
    private lateinit var btnTestMic: Button
    private lateinit var tvMicStatus: TextView
    private lateinit var tvWizardKeysSummary: TextView
    private lateinit var btnFinishWizard: Button

    // Guided special-permission chain state
    private var permissionChainActive = false
    private var requestedOverlayInChain = false
    private var requestedBatteryInChain = false
    private var requestedAccessibilityInChain = false

    private var modelDownloadJob: Job? = null
    private var voskDownloadJob: Job? = null
    private var pendingKeyEditText: EditText? = null

    private val runtimePermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshPermissionChecks()
        if (permissionChainActive) {
            advanceSpecialPermissionChain()
        }
    }

    private val txtFilePicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                val text = contentResolver.openInputStream(uri)?.use {
                    it.readBytes().toString(StandardCharsets.UTF_8)
                }.orEmpty()
                pendingKeyEditText?.let { et ->
                    val existing = et.text.toString()
                    val merged = if (existing.isBlank()) text else "$existing\n$text"
                    et.setText(merged)
                    et.setSelection(merged.length)
                }
            } catch (e: Exception) {
                Toast.makeText(this, "Could not read file: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_setup_wizard)

        prefs = PrefsManager(this)
        modelDownloader = ModelDownloadManager(this)
        voskDownloader = VoskModelDownloader(this)
        micTester = MicLevelTester(this)
        systemMonitor = SystemMonitor(this)

        bindViews()
        setupListeners()
        refreshAllStatuses()
    }

    private fun bindViews() {
        tvWizardRamBanner = findViewById(R.id.tvWizardRamBanner)
        cbOptionalPhoneContacts = findViewById(R.id.cbOptionalPhoneContacts)
        cbOptionalAccessibility = findViewById(R.id.cbOptionalAccessibility)
        tvPermMic = findViewById(R.id.tvPermMic)
        tvPermNotif = findViewById(R.id.tvPermNotif)
        tvPermOverlay = findViewById(R.id.tvPermOverlay)
        tvPermBattery = findViewById(R.id.tvPermBattery)
        tvPermAccessibility = findViewById(R.id.tvPermAccessibility)

        pbModelDownload = findViewById(R.id.pbModelDownload)
        tvModelStatus = findViewById(R.id.tvModelStatus)
        btnDownloadModel = findViewById(R.id.btnDownloadModel)

        rbVoskEnIn = findViewById(R.id.rbVoskEnIn)
        rbVoskHi = findViewById(R.id.rbVoskHi)
        pbVoskDownload = findViewById(R.id.pbVoskDownload)
        tvVoskStatus = findViewById(R.id.tvVoskStatus)
        btnDownloadVosk = findViewById(R.id.btnDownloadVosk)

        pbMicLevel = findViewById(R.id.pbMicLevel)
        btnTestMic = findViewById(R.id.btnTestMic)
        tvMicStatus = findViewById(R.id.tvMicStatus)
        tvWizardKeysSummary = findViewById(R.id.tvWizardKeysSummary)
        btnFinishWizard = findViewById(R.id.btnFinishWizard)
    }

    private fun setupListeners() {
        val app = application as NovaApplication

        // One-Tap "Grant All Permissions" guided chain
        findViewById<Button>(R.id.btnGrantAllPermissions).setOnClickListener {
            permissionChainActive = true
            requestedOverlayInChain = false
            requestedBatteryInChain = false
            requestedAccessibilityInChain = false
            val perms = PermissionManager.buildRuntimePermissionsArray(cbOptionalPhoneContacts.isChecked)
            runtimePermLauncher.launch(perms)
        }

        // Step 1: Local 0.5B GGUF Downloader
        btnDownloadModel.setOnClickListener {
            if (modelDownloadJob?.isActive == true) {
                modelDownloadJob?.cancel()
                btnDownloadModel.text = "Download 0.5B Model"
                tvModelStatus.text = "Download paused (.part saved safely)."
                return@setOnClickListener
            }
            btnDownloadModel.text = "Cancel Download"
            modelDownloadJob = lifecycleScope.launch {
                val res = modelDownloader.downloadDefaultModel { pct, dlMb, totalMb ->
                    runOnUiThread {
                        pbModelDownload.progress = pct
                        tvModelStatus.text = String.format("Downloading: %.1f / %.1f MB (%d%%)", dlMb, totalMb, pct)
                    }
                }
                btnDownloadModel.text = "Download 0.5B Model"
                if (res.isSuccess) {
                    tvModelStatus.text = "Installed: ${res.getOrNull()?.name}. Running Ping self-test..."
                    val testRes = app.localEngine.runPingSelfTest()
                    tvModelStatus.text = "$testRes\n${systemMonitor.formatRamLine()}"
                } else {
                    tvModelStatus.text = "Download error: ${res.exceptionOrNull()?.message}"
                }
            }
        }

        findViewById<Button>(R.id.btnSelfTestModel).setOnClickListener {
            tvModelStatus.text = "Running Ping -> OK self-test..."
            lifecycleScope.launch {
                val testRes = app.localEngine.runPingSelfTest()
                tvModelStatus.text = "$testRes\n${systemMonitor.formatRamLine()}"
            }
        }

        // Step 2: Offline Vosk Model Installer
        btnDownloadVosk.setOnClickListener {
            if (voskDownloadJob?.isActive == true) {
                voskDownloadJob?.cancel()
                btnDownloadVosk.text = "Install Selected Offline Vosk Model"
                tvVoskStatus.text = "Vosk download cancelled."
                return@setOnClickListener
            }
            val selected = when {
                rbVoskEnIn.isChecked -> VoskModelOption.INDIAN_ENGLISH
                rbVoskHi.isChecked -> VoskModelOption.HINDI
                else -> VoskModelOption.US_ENGLISH
            }
            btnDownloadVosk.text = "Cancel Vosk Download"
            voskDownloadJob = lifecycleScope.launch {
                val res = voskDownloader.downloadAndExtract(selected) { pct, msg ->
                    runOnUiThread {
                        pbVoskDownload.progress = pct
                        tvVoskStatus.text = msg
                    }
                }
                btnDownloadVosk.text = "Install Selected Offline Vosk Model"
                if (res.isSuccess) {
                    tvVoskStatus.text = "Ready offline: ${res.getOrNull()?.name}"
                } else {
                    tvVoskStatus.text = "Vosk error: ${res.exceptionOrNull()?.message}"
                }
            }
        }

        // Live Mic Level Tester
        btnTestMic.setOnClickListener {
            if (micTester.isRunning()) {
                micTester.stop()
                btnTestMic.text = "Start Mic Test"
                pbMicLevel.progress = 0
                tvMicStatus.text = "Mic test stopped."
            } else {
                btnTestMic.text = "Stop Mic Test"
                tvMicStatus.text = "Speak now — verifying 16 kHz capture..."
                micTester.start(
                    scope = lifecycleScope,
                    onLevel = { pct, _ ->
                        pbMicLevel.progress = pct
                        if (pct > 15) {
                            tvMicStatus.text = "Mic confirmed active! Level: $pct%"
                        }
                    },
                    onError = { err ->
                        btnTestMic.text = "Start Mic Test"
                        tvMicStatus.text = err
                    }
                )
            }
        }

        // Step 4: Bulk API Key Importer inside Wizard
        findViewById<Button>(R.id.btnWizardImportKeys).setOnClickListener {
            ApiKeyImportDialog.show(
                context = this,
                apiKeyStore = app.apiKeyStore,
                onPickTxtFileRequested = { targetEt ->
                    pendingKeyEditText = targetEt
                    txtFilePicker.launch(arrayOf("text/plain", "text/*", "*/*"))
                },
                onImported = {
                    tvWizardKeysSummary.text = app.apiKeyStore.getSummaryText()
                }
            )
        }

        // Finish Wizard (gated on core permissions: Microphone + Notifications)
        btnFinishWizard.setOnClickListener {
            if (!PermissionManager.hasCorePermissions(this)) {
                Toast.makeText(
                    this,
                    "Please tap GRANT ALL PERMISSIONS first (Microphone & Notifications required).",
                    Toast.LENGTH_LONG
                ).show()
                return@setOnClickListener
            }
            micTester.stop()
            prefs.isSetupComplete = true
            startActivity(Intent(this, MainActivity::class.java))
            finish()
        }
    }

    private fun advanceSpecialPermissionChain() {
        if (!PermissionManager.hasOverlayPermission(this) && !requestedOverlayInChain) {
            requestedOverlayInChain = true
            Toast.makeText(this, "Enable 'Display over other apps' for Nova Pop-Up, then press Back", Toast.LENGTH_LONG).show()
            try {
                startActivity(PermissionManager.overlaySettingsIntent(this))
                return
            } catch (_: Exception) {
            }
        }

        if (!PermissionManager.hasBatteryOptimizationExemption(this) && !requestedBatteryInChain) {
            requestedBatteryInChain = true
            try {
                startActivity(PermissionManager.batteryOptimizationIntent(this))
                return
            } catch (_: Exception) {
            }
        }

        if (cbOptionalAccessibility.isChecked &&
            !PermissionManager.hasAccessibilityPermission(this) &&
            !requestedAccessibilityInChain
        ) {
            requestedAccessibilityInChain = true
            Toast.makeText(this, "Enable 'Nova Hands-Free Automation' in Accessibility, then press Back", Toast.LENGTH_LONG).show()
            try {
                startActivity(PermissionManager.accessibilitySettingsIntent())
                return
            } catch (_: Exception) {
            }
        }

        permissionChainActive = false
        refreshPermissionChecks()
    }

    private fun refreshAllStatuses() {
        val app = application as NovaApplication
        tvWizardRamBanner.text = systemMonitor.formatRamLine()
        refreshPermissionChecks()

        if (modelDownloader.isDefaultModelInstalled()) {
            pbModelDownload.progress = 100
            tvModelStatus.text = "Installed: ${ModelDownloadManager.DEFAULT_GGUF_FILENAME}"
        } else {
            tvModelStatus.text = "Not downloaded yet (optional if using Termux or Cloud keys)."
        }

        val installedVosk = voskDownloader.findInstalledModelDir()
        if (installedVosk != null) {
            pbVoskDownload.progress = 100
            tvVoskStatus.text = "Installed offline: ${installedVosk.name}"
        } else {
            tvVoskStatus.text = "No offline Vosk model installed yet."
        }

        tvWizardKeysSummary.text = app.apiKeyStore.getSummaryText()
    }

    private fun refreshPermissionChecks() {
        val mic = PermissionManager.hasMicPermission(this)
        val notif = PermissionManager.hasNotificationPermission(this)
        val overlay = PermissionManager.hasOverlayPermission(this)
        val battery = PermissionManager.hasBatteryOptimizationExemption(this)
        val access = PermissionManager.hasAccessibilityPermission(this)

        setPermLine(tvPermMic, mic, "Microphone (Required)")
        setPermLine(tvPermNotif, notif, "Notifications (Required)")
        setPermLine(tvPermOverlay, overlay, "Display Over Other Apps (Floating Pop-Up)")
        setPermLine(tvPermBattery, battery, "Ignore Battery Optimizations (Background OpenNova)")
        setPermLine(tvPermAccessibility, access, "Accessibility Service (Optional)")

        val coreReady = mic && notif
        btnFinishWizard.isEnabled = coreReady
        btnFinishWizard.alpha = if (coreReady) 1.0f else 0.45f
    }

    private fun setPermLine(tv: TextView, granted: Boolean, label: String) {
        tv.text = if (granted) "✓  $label" else "✕  $label"
        tv.setTextColor(
            ContextCompat.getColor(this, if (granted) R.color.nova_emerald else R.color.nova_red)
        )
    }

    override fun onResume() {
        super.onResume()
        tvWizardRamBanner.text = systemMonitor.formatRamLine()
        refreshPermissionChecks()
        if (permissionChainActive) {
            advanceSpecialPermissionChain()
        }
    }

    override fun onDestroy() {
        micTester.stop()
        super.onDestroy()
    }
}
