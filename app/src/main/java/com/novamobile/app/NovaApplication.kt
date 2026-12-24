package com.novamobile.app

import android.app.Application
import android.content.ComponentCallbacks2
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.novamobile.app.ai.AiOrchestrator
import com.novamobile.app.ai.CloudAiClient
import com.novamobile.app.ai.LocalLlamaEngine
import com.novamobile.app.automation.PhoneAutomationEngine
import com.novamobile.app.automation.VoiceAgentController
import com.novamobile.app.data.NovaDatabaseHelper
import com.novamobile.app.files.DocumentReader
import com.novamobile.app.files.FileStorageManager
import com.novamobile.app.files.PdfDocumentGenerator
import com.novamobile.app.keys.ApiKeyStore
import com.novamobile.app.visual.WebPhotoFetcher
import com.novamobile.app.voice.NovaTtsManager

class NovaApplication : Application(), ImageLoaderFactory {
    lateinit var dbHelper: NovaDatabaseHelper; private set
    lateinit var apiKeyStore: ApiKeyStore; private set
    lateinit var localEngine: LocalLlamaEngine; private set
    lateinit var cloudClient: CloudAiClient; private set
    lateinit var automationEngine: PhoneAutomationEngine; private set
    lateinit var photoFetcher: WebPhotoFetcher; private set
    lateinit var fileStorageManager: FileStorageManager; private set
    lateinit var documentReader: DocumentReader; private set
    lateinit var pdfGenerator: PdfDocumentGenerator; private set
    lateinit var ttsManager: NovaTtsManager; private set
    lateinit var voiceAgentController: VoiceAgentController; private set
    lateinit var orchestrator: AiOrchestrator; private set

    override fun onCreate() {
        super.onCreate()
        dbHelper = NovaDatabaseHelper(this)
        apiKeyStore = ApiKeyStore(this)
        localEngine = LocalLlamaEngine(this)
        cloudClient = CloudAiClient(apiKeyStore)
        automationEngine = PhoneAutomationEngine(this, dbHelper)
        photoFetcher = WebPhotoFetcher(this)
        fileStorageManager = FileStorageManager(this)
        documentReader = DocumentReader(this)
        pdfGenerator = PdfDocumentGenerator(this)
        ttsManager = NovaTtsManager(this, apiKeyStore)
        voiceAgentController = VoiceAgentController(
            this, cloudClient, localEngine, apiKeyStore, automationEngine, ttsManager
        )
        orchestrator = AiOrchestrator(
            this, dbHelper, localEngine, cloudClient,
            apiKeyStore, automationEngine, photoFetcher, fileStorageManager,
            pdfGenerator, voiceAgentController
        )
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.10).build() }
        .diskCache { DiskCache.Builder().directory(cacheDir.resolve("nova_img_cache")).maxSizeBytes(25L * 1024L * 1024L).build() }
        .allowRgb565(true).allowHardware(false).respectCacheHeaders(false).build()

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            localEngine.unloadModelNow()
            ttsManager.unloadOfflineTts()
        }
    }
}
