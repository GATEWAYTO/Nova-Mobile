package com.novamobile.app.ai

import android.content.Context
import com.novamobile.app.data.ChatMessage
import com.novamobile.app.data.ModelDownloadManager
import com.novamobile.app.data.PrefsManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

class LocalLlamaEngine(private val context: Context) {

    private val prefs = PrefsManager(context)
    private val modelManager = ModelDownloadManager(context)
    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val loadMutex = Mutex()

    @Volatile
    private var loadedModelPath: String? = null
    private var idleUnloadJob: Job? = null

    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    private fun buildSafetyConfig(): LlamaSafetyConfig {
        val ctxSize = if (prefs.extendedContext2048) 2048 else 1024
        val maxTok = if (prefs.quickAnswerMode) 256 else 512
        return LlamaSafetyConfig(
            nCtx = ctxSize, nBatch = 128,
            nThreads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4),
            useMmap = true, useMlock = false,
            repeatPenalty = 1.15f, frequencyPenalty = 0.35f, presencePenalty = 0.25f, topP = 0.9f,
            maxTokens = maxTok
        ).clamped()
    }

    private fun scheduleIdleUnload() {
        idleUnloadJob?.cancel()
        idleUnloadJob = engineScope.launch {
            delay(180_000L)
            unloadModelNow()
        }
    }

    fun unloadModelNow() {
        idleUnloadJob?.cancel()
        if (LlamaJniBridge.isNativeAvailable && loadedModelPath != null) {
            try { LlamaJniBridge.nativeUnloadModel() } catch (_: Throwable) {}
            loadedModelPath = null
        }
        val endpoint = prefs.localEndpointUrl
        if (endpoint.contains(":11434")) {
            engineScope.launch {
                try {
                    val payload = JSONObject().put("model", prefs.ollamaModelName).put("keep_alive", 0)
                    val req = Request.Builder().url("$endpoint/api/generate")
                        .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
                    client.newCall(req).execute().close()
                } catch (_: Exception) {}
            }
        }
    }

    suspend fun generate(
        systemPrompt: String,
        history: List<ChatMessage>,
        userMessage: String,
        maxTokensOverride: Int? = null,
        onPartialUpdate: (String) -> Unit
    ): Result<AiResponse> = withContext(Dispatchers.IO) {
        val baseCfg = buildSafetyConfig()
        val cfg = if (maxTokensOverride != null) baseCfg.copy(maxTokens = maxTokensOverride.coerceIn(128, 768)) else baseCfg

        // 1. Standalone on-device JNI llama.cpp
        val ggufPath = prefs.installedGgufPath ?: modelManager.getDefaultModelFile().absolutePath
        var jniFailureMsg: String? = null
        if (LlamaJniBridge.isNativeAvailable && File(ggufPath).exists()) {
            val jniResult = generateViaJni(ggufPath, cfg, systemPrompt, history, userMessage, onPartialUpdate)
            if (jniResult.isSuccess) {
                scheduleIdleUnload()
                return@withContext jniResult
            }
            jniFailureMsg = jniResult.exceptionOrNull()?.let { "${it.javaClass.simpleName}: ${it.message}" }
        }

        // 2. Optional external local server fallback (Termux llama-server / Ollama)
        val endpoint = prefs.localEndpointUrl
        val serverResult = if (endpoint.contains(":11434")) {
            generateViaOllama(endpoint, cfg, systemPrompt, history, userMessage, onPartialUpdate)
        } else {
            generateViaLlamaServer(endpoint, cfg, systemPrompt, history, userMessage, onPartialUpdate)
        }
        if (serverResult.isSuccess) {
            scheduleIdleUnload()
            return@withContext serverResult
        }

        val fallbackEndpoint = if (endpoint.contains(":11434")) "http://127.0.0.1:8080" else "http://127.0.0.1:11434"
        val altResult = if (fallbackEndpoint.contains(":11434")) {
            generateViaOllama(fallbackEndpoint, cfg, systemPrompt, history, userMessage, onPartialUpdate)
        } else {
            generateViaLlamaServer(fallbackEndpoint, cfg, systemPrompt, history, userMessage, onPartialUpdate)
        }
        if (altResult.isSuccess) {
            scheduleIdleUnload()
            return@withContext altResult
        }

        val detail = if (jniFailureMsg != null) {
            "Local JNI error ($jniFailureMsg). Try closing background apps to free RAM or import a Cloud API key."
        } else {
            "Download the 0.5B GGUF model in Setup Wizard or import a Cloud API key in Settings."
        }
        Result.failure(IllegalStateException(detail))
    }

    private suspend fun generateViaJni(
        modelPath: String, cfg: LlamaSafetyConfig, systemPrompt: String,
        history: List<ChatMessage>, userMessage: String, onPartialUpdate: (String) -> Unit
    ): Result<AiResponse> = loadMutex.withLock {
        try {
            if (loadedModelPath != modelPath) {
                if (loadedModelPath != null) {
                    LlamaJniBridge.nativeUnloadModel()
                    loadedModelPath = null
                }
                val loaded = LlamaJniBridge.nativeLoadModel(
                    modelPath, cfg.nCtx, cfg.nBatch, cfg.nThreads, cfg.useMmap, cfg.useMlock
                )
                if (!loaded) return@withLock Result.failure(IllegalStateException("JNI model load returned false"))
                loadedModelPath = modelPath
            }

            val prompt = formatQwenChatMlPrompt(systemPrompt, history, userMessage)
            val utf8Decoder = Utf8StreamDecoder()
            val loopBreaker = RepetitionLoopBreaker()
            var corrupted = false

            val rawReturned = LlamaJniBridge.nativeGenerate(
                prompt, cfg.maxTokens, cfg.repeatPenalty, cfg.frequencyPenalty, cfg.presencePenalty, cfg.topP,
                object : LlamaJniBridge.TokenByteCallback {
                    override fun onTokenBytes(bytes: ByteArray): Boolean {
                        val decoded = utf8Decoder.decodeChunk(bytes)
                        if (decoded.isEmpty()) return true
                        val check = loopBreaker.appendAndCheck(decoded)
                        onPartialUpdate(check.cleanText)
                        if (check.shouldStop) {
                            corrupted = check.corrupted
                            LlamaJniBridge.nativeRequestStop()
                            return false
                        }
                        return true
                    }
                }
            )

            val tail = utf8Decoder.flush()
            val finalCheck = loopBreaker.appendAndCheck(tail)
            val candidateText = finalCheck.cleanText.ifBlank { rawReturned }
            val finalText = TextSanitizer.sanitizeFinalText(candidateText)
            val isBad = corrupted || finalCheck.corrupted || TextSanitizer.isCorrupted(finalText)
            val displayText = when {
                finalText.isNotBlank() -> finalText
                corrupted -> "I stopped a noisy local output. Please ask again."
                else -> "Local model returned an empty reply. Tap Clear to reset chat context and try again."
            }
            Result.success(
                AiResponse(
                    text = displayText,
                    providerLabel = "Local 0.5B (JNI)",
                    isCorrupted = isBad
                )
            )
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    private fun generateViaLlamaServer(
        endpoint: String, cfg: LlamaSafetyConfig, systemPrompt: String,
        history: List<ChatMessage>, userMessage: String, onPartialUpdate: (String) -> Unit
    ): Result<AiResponse> {
        return try {
            val bodyJson = JSONObject().apply {
                put("model", "qwen2.5-0.5b")
                put("messages", buildOpenAiMessages(systemPrompt, history, userMessage))
                put("stream", true)
                put("max_tokens", cfg.maxTokens)
                put("repeat_penalty", cfg.repeatPenalty.toDouble())
                put("frequency_penalty", cfg.frequencyPenalty.toDouble())
                put("presence_penalty", cfg.presencePenalty.toDouble())
                put("top_p", cfg.topP.toDouble())
                put("temperature", 0.65)
            }
            val req = Request.Builder().url("$endpoint/v1/chat/completions")
                .header("Accept", "text/event-stream; charset=utf-8")
                .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return Result.failure(IllegalStateException("llama-server HTTP ${resp.code}"))
                val stream = resp.body?.byteStream() ?: return Result.failure(IllegalStateException("Empty stream"))
                val reader = BufferedInputStream(stream).bufferedReader(StandardCharsets.UTF_8)
                val loopBreaker = RepetitionLoopBreaker()
                var corrupted = false
                var line: String? = reader.readLine()
                while (line != null) {
                    val trimmed = line.trim()
                    if (trimmed.startsWith("data:")) {
                        val payload = trimmed.removePrefix("data:").trim()
                        if (payload == "[DONE]") break
                        val delta = extractSseDelta(payload)
                        if (delta.isNotEmpty()) {
                            val check = loopBreaker.appendAndCheck(delta)
                            onPartialUpdate(check.cleanText)
                            if (check.shouldStop) { corrupted = check.corrupted; break }
                        }
                    }
                    line = reader.readLine()
                }
                val finalText = TextSanitizer.sanitizeFinalText(loopBreaker.currentText())
                Result.success(AiResponse(finalText.ifBlank { "Filtered noisy output." }, "Local 0.5B (llama-server)", isCorrupted = corrupted || TextSanitizer.isCorrupted(finalText)))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun generateViaOllama(
        endpoint: String, cfg: LlamaSafetyConfig, systemPrompt: String,
        history: List<ChatMessage>, userMessage: String, onPartialUpdate: (String) -> Unit
    ): Result<AiResponse> {
        return try {
            val options = JSONObject().apply {
                put("num_ctx", cfg.nCtx); put("num_batch", cfg.nBatch); put("num_thread", cfg.nThreads)
                put("use_mmap", cfg.useMmap); put("use_mlock", cfg.useMlock); put("num_predict", cfg.maxTokens)
                put("repeat_penalty", cfg.repeatPenalty.toDouble()); put("frequency_penalty", cfg.frequencyPenalty.toDouble())
                put("presence_penalty", cfg.presencePenalty.toDouble()); put("top_p", cfg.topP.toDouble()); put("temperature", 0.65)
            }
            val bodyJson = JSONObject().put("model", prefs.ollamaModelName)
                .put("messages", buildOpenAiMessages(systemPrompt, history, userMessage))
                .put("stream", true).put("keep_alive", "3m").put("options", options)

            val req = Request.Builder().url("$endpoint/api/chat")
                .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return Result.failure(IllegalStateException("Ollama HTTP ${resp.code}"))
                val stream = resp.body?.byteStream() ?: return Result.failure(IllegalStateException("Empty stream"))
                val reader = BufferedInputStream(stream).bufferedReader(StandardCharsets.UTF_8)
                val loopBreaker = RepetitionLoopBreaker()
                var corrupted = false
                var line: String? = reader.readLine()
                while (line != null) {
                    if (line.isNotBlank()) {
                        try {
                            val obj = JSONObject(line)
                            val chunk = obj.optJSONObject("message")?.optString("content").orEmpty()
                            if (chunk.isNotEmpty()) {
                                val check = loopBreaker.appendAndCheck(chunk)
                                onPartialUpdate(check.cleanText)
                                if (check.shouldStop) { corrupted = check.corrupted; break }
                            }
                            if (obj.optBoolean("done", false)) break
                        } catch (_: Exception) {}
                    }
                    line = reader.readLine()
                }
                val finalText = TextSanitizer.sanitizeFinalText(loopBreaker.currentText())
                Result.success(AiResponse(finalText.ifBlank { "Filtered noisy output." }, "Local 0.5B (Ollama)", isCorrupted = corrupted || TextSanitizer.isCorrupted(finalText)))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun runPingSelfTest(): String = withContext(Dispatchers.IO) {
        val result = generate("Reply with only OK.", emptyList(), "Ping", null) {}
        if (result.isSuccess) {
            "PASS (${result.getOrNull()?.providerLabel}): Ping -> \"${result.getOrNull()?.text.orEmpty().take(32)}\""
        } else {
            if (modelManager.isDefaultModelInstalled()) "GGUF present, JNI status=${LlamaJniBridge.isNativeAvailable}."
            else "Model not downloaded yet."
        }
    }

    suspend fun checkServerStatus(): String = withContext(Dispatchers.IO) {
        val report = StringBuilder()
        report.append("• Standalone JNI Engine: ${if (LlamaJniBridge.isNativeAvailable) "EMBEDDED & READY" else "NOT BUNDLED"}\n")
        report.append("• Local 0.5B GGUF Model: ${if (modelManager.isDefaultModelInstalled()) "DOWNLOADED" else "NOT DOWNLOADED"}\n")

        val targets = listOf(prefs.localEndpointUrl, "http://127.0.0.1:8080", "http://127.0.0.1:11434").distinct()
        for (url in targets) {
            val probeUrl = if (url.contains(":11434")) "$url/api/tags" else "$url/health"
            val start = System.currentTimeMillis()
            val status = try {
                client.newCall(Request.Builder().url(probeUrl).get().build()).execute().use { resp ->
                    val ms = System.currentTimeMillis() - start
                    if (resp.isSuccessful) "RUNNING (${resp.code}, ${ms} ms)" else "HTTP ${resp.code} (${ms} ms)"
                }
            } catch (_: Exception) { "OFFLINE" }
            report.append("• External $url → $status\n")
        }
        report.toString().trim()
    }

    private fun buildOpenAiMessages(systemPrompt: String, history: List<ChatMessage>, userMessage: String): JSONArray {
        val arr = JSONArray().put(JSONObject().put("role", "system").put("content", systemPrompt))
        history.filter { !it.isCorrupted }.takeLast(6).forEach { msg ->
            arr.put(JSONObject().put("role", msg.role).put("content", msg.content.take(350)))
        }
        arr.put(JSONObject().put("role", "user").put("content", userMessage))
        return arr
    }

    private fun formatQwenChatMlPrompt(systemPrompt: String, history: List<ChatMessage>, userMessage: String): String {
        val sb = StringBuilder()
        sb.append("<|im_start|>system\n").append(systemPrompt).append("<|im_end|>\n")
        history.filter { !it.isCorrupted }.takeLast(6).forEach { msg ->
            sb.append("<|im_start|>").append(msg.role).append("\n").append(msg.content.take(350)).append("<|im_end|>\n")
        }
        sb.append("<|im_start|>user\n").append(userMessage).append("<|im_end|>\n<|im_start|>assistant\n")
        return sb.toString()
    }

    private fun extractSseDelta(jsonPayload: String): String = try {
        val choices = JSONObject(jsonPayload).optJSONArray("choices")
        if (choices == null || choices.length() == 0) ""
        else {
            val choice = choices.getJSONObject(0)
            choice.optJSONObject("delta")?.optString("content") ?: choice.optString("text", "")
        }
    } catch (_: Exception) { "" }
}
