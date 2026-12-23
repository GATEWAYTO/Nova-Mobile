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
import com.novamobile.app.data.NovaDatabaseHelper
import com.novamobile.app.keys.ApiKeyStore
import com.novamobile.app.visual.WebPhotoFetcher
import com.novamobile.app.voice.NovaTtsManager

class NovaApplication : Application(), ImageLoaderFactory {

    lateinit var dbHelper: NovaDatabaseHelper
        private set
    lateinit var apiKeyStore: ApiKeyStore
        private set
    lateinit var localEngine: LocalLlamaEngine
        private set
    lateinit var cloudClient: CloudAiClient
        private set
    lateinit var automationEngine: PhoneAutomationEngine
        private set
    lateinit var photoFetcher: WebPhotoFetcher
        private set
    lateinit var orchestrator: AiOrchestrator
        private set
    lateinit var ttsManager: NovaTtsManager
        private set

    override fun onCreate() {
        super.onCreate()
        dbHelper = NovaDatabaseHelper(this)
        apiKeyStore = ApiKeyStore(this)
        localEngine = LocalLlamaEngine(this)
        cloudClient = CloudAiClient(apiKeyStore)
        automationEngine = PhoneAutomationEngine(this, dbHelper)
        photoFetcher = WebPhotoFetcher(this)
        orchestrator = AiOrchestrator(
            context = this,
            localEngine = localEngine,
            cloudClient = cloudClient,
            keyStore = apiKeyStore,
            automationEngine = automationEngine,
            photoFetcher = photoFetcher
        )
        ttsManager = NovaTtsManager(this)
    }

    /**
     * Strict 2 GB RAM bounded Coil image loader (max 10% heap cache, 25 MB disk cache, RGB_565).
     */
    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.10)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("nova_img_cache"))
                    .maxSizeBytes(25L * 1024L * 1024L)
                    .build()
            }
            .allowRgb565(true)
            .allowHardware(false)
            .respectCacheHeaders(false)
            .build()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            // Immediately unload 0.5B local GGUF model to prevent Android LMK OOM kills on 2 GB RAM phones
            localEngine.unloadModelNow()
        }
    }
}
