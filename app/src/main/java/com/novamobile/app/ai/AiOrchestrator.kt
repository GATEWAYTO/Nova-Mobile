package com.novamobile.app.ai

import android.content.Context
import com.novamobile.app.automation.PhoneAutomationEngine
import com.novamobile.app.data.ChatMessage
import com.novamobile.app.data.PrefsManager
import com.novamobile.app.keys.ApiKeyStore
import com.novamobile.app.visual.VisualExplainerDetector
import com.novamobile.app.visual.VisualPhoto
import com.novamobile.app.visual.WebPhotoFetcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

class AiOrchestrator(
    private val context: Context,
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
        onPartialUpdate: (String) -> Unit
    ): AiResponse = coroutineScope {
        // 1. Check instant offline phone automation & SQLite note commands first
        val autoReply = automationEngine.tryHandleCommand(userQuery)
        if (autoReply != null) {
            return@coroutineScope AiResponse(
                text = autoReply,
                providerLabel = "Offline Utility",
                photos = emptyList()
            )
        }

        // 2. Kick off zero-API-key Visual Web-Photo Explainer in parallel if triggered
        val needsVisuals = prefs.visualModeForced || VisualExplainerDetector.shouldFetchVisuals(userQuery)
        val visualDeferred = if (needsVisuals) {
            val topic = VisualExplainerDetector.extractTopic(userQuery)
            async(Dispatchers.IO) { photoFetcher.fetchPhotosForTopic(topic) }
        } else {
            null
        }

        val systemPrompt = buildSystemPrompt(prefs.quickAnswerMode)
        val maxTokens = if (prefs.quickAnswerMode) 256 else 512

        // 3. Route according to Cloud-First or Local-First toggle with full failover
        val aiRes = if (prefs.cloudFirst && keyStore.hasAnyCloudKey()) {
            val cloud = cloudClient.generateWithFailover(systemPrompt, history, userQuery, maxTokens)
            if (cloud.isSuccess) {
                cloud.getOrThrow()
            } else {
                val local = localEngine.generate(systemPrompt, history, userQuery, onPartialUpdate)
                local.getOrElse { err ->
                    AiResponse(
                        text = buildOfflineHint(err.message),
                        providerLabel = "Fallback",
                        isCorrupted = true
                    )
                }
            }
        } else {
            val local = localEngine.generate(systemPrompt, history, userQuery, onPartialUpdate)
            if (local.isSuccess) {
                local.getOrThrow()
            } else if (keyStore.hasAnyCloudKey()) {
                val cloud = cloudClient.generateWithFailover(systemPrompt, history, userQuery, maxTokens)
                cloud.getOrElse { err ->
                    AiResponse(
                        text = buildOfflineHint(err.message),
                        providerLabel = "Fallback",
                        isCorrupted = true
                    )
                }
            } else {
                AiResponse(
                    text = buildOfflineHint(local.exceptionOrNull()?.message),
                    providerLabel = "Setup Needed",
                    isCorrupted = true
                )
            }
        }

        val photos: List<VisualPhoto> = try {
            visualDeferred?.await() ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }

        aiRes.copy(photos = photos)
    }

    private fun buildSystemPrompt(quickMode: Boolean): String {
        return if (quickMode) {
            "You are Nova Mobile, a concise personal voice assistant. Reply clearly in 2-4 short sentences in the user's language (English, Hindi, or Hinglish). Never repeat words."
        } else {
            "You are Nova Mobile, a helpful hands-free personal AI assistant on Android. Answer clearly and accurately in the user's language (English, Hindi, or Hinglish) with clean formatting."
        }
    }

    private fun buildOfflineHint(reason: String?): String {
        return "Nova could not reach a local 0.5B server or cloud AI key.\n" +
            "• Offline: Start llama-server (port 8080) or Ollama (port 11434) in Termux, or bundle libnova_llama.so.\n" +
            "• Cloud: Open Settings → Import API Keys from Text.\n" +
            if (!reason.isNullOrBlank()) "Details: $reason" else ""
    }
}
