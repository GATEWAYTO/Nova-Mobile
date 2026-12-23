package com.novamobile.app.ai

import android.content.Context
import com.novamobile.app.automation.NovaAccessibilityService
import com.novamobile.app.automation.PhoneAutomationEngine
import com.novamobile.app.data.ChatMessage
import com.novamobile.app.data.HistoryMemoryRecall
import com.novamobile.app.data.NovaDatabaseHelper
import com.novamobile.app.data.PrefsManager
import com.novamobile.app.keys.ApiKeyStore
import com.novamobile.app.visual.ScreenExplainDetector
import com.novamobile.app.visual.VisualExplainerDetector
import com.novamobile.app.visual.VisualPhoto
import com.novamobile.app.visual.WebPhotoFetcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay

class AiOrchestrator(
    private val context: Context,
    private val dbHelper: NovaDatabaseHelper,
    val localEngine: LocalLlamaEngine,
    val cloudClient: CloudAiClient,
    private val keyStore: ApiKeyStore,
    private val automationEngine: PhoneAutomationEngine,
    private val photoFetcher: WebPhotoFetcher
) {
    private val prefs = PrefsManager(context)

    suspend fun handleUserQuery(
        userQuery: String,
        history: List<ChatMessage>,
        onBeforeScreenshot: (() -> Unit)? = null,
        onStatusUpdate: ((String) -> Unit)? = null,
        onPartialUpdate: (String) -> Unit
    ): AiResponse = coroutineScope {
        if (ScreenExplainDetector.isScreenQuery(userQuery)) {
            return@coroutineScope captureAndExplainScreen(userQuery, onBeforeScreenshot, onStatusUpdate)
        }

        val autoReply = automationEngine.tryHandleCommand(userQuery)
        if (autoReply != null) {
            return@coroutineScope AiResponse(text = autoReply, providerLabel = "Offline Utility")
        }

        val needsVisuals = prefs.visualModeForced || VisualExplainerDetector.shouldFetchVisuals(userQuery)
        val visualDeferred = if (needsVisuals) {
            val topic = VisualExplainerDetector.extractTopic(userQuery)
            if (topic.isNotBlank()) async(Dispatchers.IO) { photoFetcher.fetchPhotosForTopic(topic) } else null
        } else null

        // Pull continuous recent history + keyword-matched relevant memories from the entire SQLite chat log
        val effectiveHistory = if (history.isNotEmpty()) history else dbHelper.getRecentMessages(12)
        val recentWindowIds = effectiveHistory.takeLast(10).map { it.id }.toSet()
        val recalledMemories = dbHelper.searchRelevantHistory(userQuery, recentWindowIds, limit = 4)
        val memoryBlock = HistoryMemoryRecall.formatMemoryBlock(recalledMemories, maxCharsPerMsg = 160)

        val systemPrompt = buildSystemPrompt(prefs.quickAnswerMode) + memoryBlock
        val maxTokens = if (prefs.quickAnswerMode) 256 else 512

        val aiRes = if (prefs.cloudFirst && keyStore.hasAnyCloudKey()) {
            val cloud = cloudClient.generateWithFailover(systemPrompt, effectiveHistory, userQuery, maxTokens)
            if (cloud.isSuccess) cloud.getOrThrow()
            else localEngine.generate(systemPrompt, effectiveHistory, userQuery, onPartialUpdate).getOrElse {
                AiResponse(text = buildOfflineHint(it.message), providerLabel = "Fallback", isCorrupted = true)
            }
        } else {
            val local = localEngine.generate(systemPrompt, effectiveHistory, userQuery, onPartialUpdate)
            if (local.isSuccess) local.getOrThrow()
            else if (keyStore.hasAnyCloudKey()) {
                cloudClient.generateWithFailover(systemPrompt, effectiveHistory, userQuery, maxTokens).getOrElse {
                    AiResponse(text = buildOfflineHint(it.message), providerLabel = "Fallback", isCorrupted = true)
                }
            } else {
                AiResponse(text = buildOfflineHint(local.exceptionOrNull()?.message), providerLabel = "Setup Needed", isCorrupted = true)
            }
        }

        val photos: List<VisualPhoto> = try { visualDeferred?.await() ?: emptyList() } catch (_: Exception) { emptyList() }
        aiRes.copy(photos = photos)
    }

    private suspend fun captureAndExplainScreen(
        userQuery: String,
        onBeforeScreenshot: (() -> Unit)?,
        onStatusUpdate: ((String) -> Unit)?
    ): AiResponse {
        val service = NovaAccessibilityService.instance
            ?: return AiResponse(
                text = "Turn on 'Nova Hands-Free Automation' in Android Settings → Accessibility so Nova can take a quick screenshot and explain what is on your screen.",
                providerLabel = "Accessibility Needed",
                isCorrupted = true
            )

        onBeforeScreenshot?.invoke()
        delay(220L)

        val base64 = service.captureScreenJpegBase64(maxDim = 960, quality = 72).getOrElse { err ->
            return AiResponse(text = "Could not capture screen: ${err.message}", providerLabel = "Screen Capture", isCorrupted = true)
        }

        onStatusUpdate?.invoke("Analyzing screen...")
        val maxTok = if (prefs.quickAnswerMode) 260 else 512
        return cloudClient.analyzeScreenImage(base64, userQuery, maxTok).getOrElse { err ->
            AiResponse(text = "Screen captured, but vision analysis failed: ${err.message}", providerLabel = "Vision Fallback", isCorrupted = true)
        }
    }

    private fun buildSystemPrompt(quickMode: Boolean): String = if (quickMode) {
        "You are Nova Mobile, a concise personal voice assistant. Reply clearly in 2-4 short sentences in the user's language (English, Hindi, or Hinglish). Never repeat words."
    } else {
        "You are Nova Mobile, a helpful hands-free personal AI assistant on Android. Answer clearly and accurately in the user's language (English, Hindi, or Hinglish) with clean formatting."
    }

    private fun buildOfflineHint(reason: String?): String =
        "Nova could not reach the local 0.5B model or a cloud AI key.\n" +
            "• Offline: Download Qwen2.5-0.5B in Setup Wizard.\n" +
            "• Cloud: Open Settings → Import API Keys from Text.\n" +
            if (!reason.isNullOrBlank()) "Details: $reason" else ""
}
