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
import com.novamobile.app.data.PrefsManager
import com.novamobile.app.keys.ApiKeyImportDialog
import kotlinx.coroutines.launch
import java.nio.charset.StandardCharsets

class SettingsActivity : AppCompatActivity() {

    private lateinit var prefs: PrefsManager
    private lateinit var tvKeysOverview: TextView
    private lateinit var tvKeyTestResults: TextView
    private lateinit var etLocalEndpoint: EditText
    private lateinit var etOllamaModel: EditText
    private lateinit var swCloudFirst: Switch
    private lateinit var swQuickAnswer: Switch
    private lateinit var swExtendedCtx: Switch
    private lateinit var swSpeakReplies: Switch

    private var pendingKeyEditText: EditText? = null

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
        setContentView(R.layout.activity_settings)

        prefs = PrefsManager(this)
        val app = application as NovaApplication

        tvKeysOverview = findViewById(R.id.tvKeysOverview)
        tvKeyTestResults = findViewById(R.id.tvKeyTestResults)
        etLocalEndpoint = findViewById(R.id.etLocalEndpoint)
        etOllamaModel = findViewById(R.id.etOllamaModel)
        swCloudFirst = findViewById(R.id.swCloudFirst)
        swQuickAnswer = findViewById(R.id.swQuickAnswer)
        swExtendedCtx = findViewById(R.id.swExtendedCtx)
        swSpeakReplies = findViewById(R.id.swSpeakReplies)

        loadSettings()

        findViewById<Button>(R.id.btnSettingsBack).setOnClickListener { finish() }

        findViewById<Button>(R.id.btnImportKeys).setOnClickListener {
            ApiKeyImportDialog.show(
                context = this,
                apiKeyStore = app.apiKeyStore,
                onPickTxtFileRequested = { targetEt ->
                    pendingKeyEditText = targetEt
                    txtFilePicker.launch(arrayOf("text/plain", "text/*", "*/*"))
                },
                onImported = {
                    tvKeysOverview.text = app.apiKeyStore.getSummaryText()
                }
            )
        }

        findViewById<Button>(R.id.btnTestAllKeys).setOnClickListener {
            tvKeyTestResults.text = "Testing all imported keys..."
            lifecycleScope.launch {
                val resultText = app.cloudClient.testAllImportedKeys()
                tvKeyTestResults.text = resultText
            }
        }

        findViewById<Button>(R.id.btnClearAllKeys).setOnClickListener {
            app.apiKeyStore.clearAll()
            tvKeysOverview.text = app.apiKeyStore.getSummaryText()
            tvKeyTestResults.text = ""
            Toast.makeText(this, "All stored API keys cleared", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnSaveSettings).setOnClickListener {
            prefs.localEndpointUrl = etLocalEndpoint.text.toString().ifBlank { "http://127.0.0.1:8080" }
            prefs.ollamaModelName = etOllamaModel.text.toString().ifBlank { "qwen2.5:0.5b" }
            prefs.cloudFirst = swCloudFirst.isChecked
            prefs.quickAnswerMode = swQuickAnswer.isChecked
            prefs.extendedContext2048 = swExtendedCtx.isChecked
            prefs.speakReplies = swSpeakReplies.isChecked
            Toast.makeText(this, "Settings saved", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnUnloadLocalModel).setOnClickListener {
            app.localEngine.unloadModelNow()
            System.gc()
            Toast.makeText(this, "Local model unloaded & RAM released", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnOpenWizard).setOnClickListener {
            startActivity(Intent(this, SetupWizardActivity::class.java))
        }
    }

    private fun loadSettings() {
        val app = application as NovaApplication
        tvKeysOverview.text = app.apiKeyStore.getSummaryText()
        etLocalEndpoint.setText(prefs.localEndpointUrl)
        etOllamaModel.setText(prefs.ollamaModelName)
        swCloudFirst.isChecked = prefs.cloudFirst
        swQuickAnswer.isChecked = prefs.quickAnswerMode
        swExtendedCtx.isChecked = prefs.extendedContext2048
        swSpeakReplies.isChecked = prefs.speakReplies
    }
}
