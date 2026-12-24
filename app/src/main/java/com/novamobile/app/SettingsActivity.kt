package com.novamobile.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.charset.StandardCharsets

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
    private lateinit var etGmailAddress: EditText
    private lateinit var etGmailAppPassword: EditText
    private lateinit var tvGmailSmtpStatus: TextView
    private var pendingKeyEditText: EditText? = null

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
        etGmailAddress = findViewById(R.id.etGmailAddress)
        etGmailAppPassword = findViewById(R.id.etGmailAppPassword)
        tvGmailSmtpStatus = findViewById(R.id.tvGmailSmtpStatus)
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
            Toast.makeText(this, "Settings saved", Toast.LENGTH_SHORT).show()
        }
        findViewById<Button>(R.id.btnUnloadLocalModel).setOnClickListener {
            app.localEngine.unloadModelNow(); System.gc()
            Toast.makeText(this, "Local model unloaded & RAM released", Toast.LENGTH_SHORT).show()
        }
        val tvLocalServerStatus = findViewById<TextView>(R.id.tvLocalServerStatus)
        findViewById<Button>(R.id.btnTestLocalServer).setOnClickListener {
            tvLocalServerStatus.text = "Checking standalone JNI engine & local servers..."
            lifecycleScope.launch { tvLocalServerStatus.text = app.localEngine.checkServerStatus() }
        }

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
                    subject = "Nova Mobile v2.0 SMTP Test",
                    body = "Your Nova Mobile v2.0 automatic Gmail sender is connected and working!"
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
