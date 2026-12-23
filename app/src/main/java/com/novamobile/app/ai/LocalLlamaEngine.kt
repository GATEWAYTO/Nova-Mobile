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
            nCtx = ctxSize,
            nBatch = 128,
            nThreads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4),
            useMmap = true,
            useMlock = false,
            repeatPenalty = 1.15f,
            frequencyPenalty = 0.35f,
            presencePenalty = 0.25f,
            topP = 0.9f,
            maxTokens = maxTok
        ).clamped()
    }

    private fun scheduleIdleUnload() {
        idleUnloadJob?.cancel()
        idleUnloadJob = engineScope.launch {
            delay(180_000L) // Auto-unload after 3 minutes idle to keep 2 GB RAM free
            unloadModelNow()
        }
    }

    fun unloadModelNow() {
        idleUnloadJob?.cancel()
        if (LlamaJniBridge.isNativeAvailable && loadedModelPath != null) {
            try {
                LlamaJniBridge.nativeUnloadModel()
            } catch (_: Throwable) {
            }
            loadedModelPath = null
        }
        val endpoint = prefs.localEndpointUrl
        if (endpoint.contains(":11434")) {
            engineScope.launch {
                try {
                    val payload = JSONObject().apply {
                        put("model", prefs.ollamaModelName)
                        put("keep_alive", 0)
                    }
                    val req = Request.Builder()
                        .url("$endpoint/api/generate")
                        .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                        .build()
                    client.newCall(req).execute().close()
                } catch (_: Exception) {
                }
            }
        }
    }

    suspend fun generate(
        systemPrompt: String,
        history: List<ChatMessage>,
        userMessage: String,
        onPartialUpdate: (String) -> Unit
    ): Result<AiResponse> = withContext(Dispatchers.IO) {
        val cfg = buildSafetyConfig()

        // 1. Try direct on-device JNI llama.cpp if native library & GGUF are ready
        val ggufPath = prefs.installedGgufPath ?: modelManager.getDefaultModelFile().absolutePath
        if (LlamaJniBridge.isNativeAvailable && File(ggufPath).exists()) {
            val jniResult = generateViaJni(ggufPath, cfg, systemPrompt, history, userMessage, onPartialUpdate)
            if (jniResult.isSuccess) {
                scheduleIdleUnload()
                return@withContext jniResult
            }
        }

        // 2. Try local Termux llama-server (127.0.0.1:8080) or Ollama (127.0.0.1:11434)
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

        // 3. Try alternate local port automatically (8080 <-> 11434)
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

        Result.failure(
            IllegalStateException(
                "Local 0.5B runtime not active on $endpoint. Start Termux llama-server/Ollama or import a Cloud API key."
            )
        )
    }

    private suspend fun generateViaJni(
        modelPath: String,
        cfg: LlamaSafetyConfig,
        systemPrompt: String,
        history: List<ChatMessage>,
        userMessage: String,
        onPartialUpdate: (String) -> Unit
    ): Result<AiResponse> = loadMutex.withLock {
        try {
            if (loadedModelPath != modelPath) {
                if (loadedModelPath != null) {
                    LlamaJniBridge.nativeUnloadModel()
                    loadedModelPath = null
                }
                val loaded = LlamaJniBridge.nativeLoadModel(
                    modelPath = modelPath,
                    nCtx = cfg.nCtx,
                    nBatch = cfg.nBatch,
                    nThreads = cfg.nThreads,
                    useMmap = cfg.useMmap,
                    useMlock = cfg.useMlock
                )
                if (!loaded) {
                    return@withLock Result.failure(IllegalStateException("JNI model load returned false"))
                }
                loadedModelPath = modelPath
            }

            val prompt = formatQwenChatMlPrompt(systemPrompt, history, userMessage)
            val utf8Decoder = Utf8StreamDecoder()
            val loopBreaker = RepetitionLoopBreaker()
            var corrupted = false

            LlamaJniBridge.nativeGenerate(
                prompt = prompt,
                maxTokens = cfg.maxTokens,
                repeatPenalty = cfg.repeatPenalty,
                frequencyPenalty = cfg.frequencyPenalty,
                presencePenalty = cfg.presencePenalty,
                topP = cfg.topP,
                callback = object : LlamaJniBridge.TokenByteCallback {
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
            val finalText = TextSanitizer.sanitizeFinalText(finalCheck.cleanText)
            val isBad = corrupted || finalCheck.corrupted || TextSanitizer.isCorrupted(finalText)
            Result.success(
                AiResponse(
                    text = if (finalText.isBlank()) "I stopped a noisy local output. Please ask again." else finalText,
                    providerLabel = "Local 0.5B (JNI)",
                    isCorrupted = isBad
                )
            )
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    private fun generateViaLlamaServer(
        endpoint: String,
        cfg: LlamaSafetyConfig,
        systemPrompt: String,
        history: List<ChatMessage>,
        userMessage: String,
        onPartialUpdate: (String) -> Unit
    ): Result<AiResponse> {
        return try {
            val messages = buildOpenAiMessages(systemPrompt, history, userMessage)
            val bodyJson = JSONObject().apply {
                put("model", "qwen2.5-0.5b")
                put("messages", messages)
                put("stream", true)
                put("max_tokens", cfg.maxTokens)
                put("n_predict", cfg.maxTokens)
                put("n_ctx", cfg.nCtx)
                put("n_batch", cfg.nBatch)
                put("n_threads", cfg.nThreads)
                put("mmap", cfg.useMmap)
                put("mlock", cfg.useMlock)
                put("repeat_penalty", cfg.repeatPenalty.toDouble())
                put("frequency_penalty", cfg.frequencyPenalty.toDouble())
                put("presence_penalty", cfg.presencePenalty.toDouble())
                put("top_p", cfg.topP.toDouble())
                put("temperature", 0.65)
            }

            val req = Request.Builder()
                .url("$endpoint/v1/chat/completions")
                .header("Accept", "text/event-stream; charset=utf-8")
                .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return Result.failure(IllegalStateException("llama-server HTTP ${resp.code}"))
                }
                val stream = resp.body?.byteStream()
                    ?: return Result.failure(IllegalStateException("Empty llama-server stream"))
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
                            if (check.shouldStop) {
                                corrupted = check.corrupted
                                break
                            }
                        }
                    }
                    line = reader.readLine()
                }

                val finalText = TextSanitizer.sanitizeFinalText(loopBreaker.currentText())
                val isBad = corrupted || TextSanitizer.isCorrupted(finalText)
                Result.success(
                    AiResponse(
                        text = if (finalText.isBlank()) "Local output was filtered due to repetition." else finalText,
                        providerLabel = "Local 0.5B (llama-server)",
                        isCorrupted = isBad
                    )
                )
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun generateViaOllama(
        endpoint: String,
        cfg: LlamaSafetyConfig,
        systemPrompt: String,
        history: List<ChatMessage>,
        userMessage: String,
        onPartialUpdate: (String) -> Unit
    ): Result<AiResponse> {
        return try {
            val messages = buildOpenAiMessages(systemPrompt, history, userMessage)
            val options = JSONObject().apply {
                put("num_ctx", cfg.nCtx)
                put("num_batch", cfg.nBatch)
                put("num_thread", cfg.nThreads)
                put("use_mmap", cfg.useMmap)
                put("use_mlock", cfg.useMlock)
                put("num_predict", cfg.maxTokens)
                put("repeat_penalty", cfg.repeatPenalty.toDouble())
                put("frequency_penalty", cfg.frequencyPenalty.toDouble())
                put("presence_penalty", cfg.presencePenalty.toDouble())
                put("top_p", cfg.topP.toDouble())
                put("temperature", 0.65)
            }
            val bodyJson = JSONObject().apply {
                put("model", prefs.ollamaModelName)
                put("messages", messages)
                put("stream", true)
                put("keep_alive", "3m")
                put("options", options)
            }

            val req = Request.Builder()
                .url("$endpoint/api/chat")
                .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return Result.failure(IllegalStateException("Ollama HTTP ${resp.code}"))
                }
                val stream = resp.body?.byteStream()
                    ?: return Result.failure(IllegalStateException("Empty Ollama stream"))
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
                                if (check.shouldStop) {
                                    corrupted = check.corrupted
                                    break
                                }
                            }
                            if (obj.optBoolean("done", false)) break
                        } catch (_: Exception) {
                        }
                    }
                    line = reader.readLine()
                }

                val finalText = TextSanitizer.sanitizeFinalText(loopBreaker.currentText())
                val isBad = corrupted || TextSanitizer.isCorrupted(finalText)
                Result.success(
                    AiResponse(
                        text = if (finalText.isBlank()) "Local output was filtered due to repetition." else finalText,
                        providerLabel = "Local 0.5B (Ollama)",
                        isCorrupted = isBad
                    )
                )
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun runPingSelfTest(): String = withContext(Dispatchers.IO) {
        val result = generate(
            systemPrompt = "Reply with only OK.",
            history = emptyList(),
            userMessage = "Ping",
            onPartialUpdate = {}
        )
        if (result.isSuccess) {
            val reply = result.getOrNull()?.text.orEmpty().take(32)
            "PASS (${result.getOrNull()?.providerLabel}): Ping -> \"$reply\""
        } else {
            val installed = modelManager.isDefaultModelInstalled()
            if (installed) {
                "GGUF verified on storage (valid GGUF header). Start Termux llama-server on ${prefs.localEndpointUrl} or compile with native JNI for live Ping -> OK."
            } else {
                "Model not downloaded yet and no local server responding at ${prefs.localEndpointUrl}."
            }
        }
    }

    private fun buildOpenAiMessages(
        systemPrompt: String,
        history: List<ChatMessage>,
        userMessage: String
    ): JSONArray {
        val arr = JSONArray()
        arr.put(JSONObject().put("role", "system").put("content", systemPrompt))
        history.filter { !it.isCorrupted }.takeLast(4).forEach { msg ->
            arr.put(JSONObject().put("role", msg.role).put("content", msg.content.take(350)))
        }
        arr.put(JSONObject().put("role", "user").put("content", userMessage))
        return arr
    }

    private fun formatQwenChatMlPrompt(
        systemPrompt: String,
        history: List<ChatMessage>,
        userMessage: String
    ): String {
        val sb = StringBuilder()
        sb.append("<|im_start|>system\n").append(systemPrompt).append("<|im_end|>\n")
        history.filter { !it.isCorrupted }.takeLast(4).forEach { msg ->
            sb.append("<|im_start|>").append(msg.role).append("\n")
                .append(msg.content.take(350)).append("<|im_end|>\n")
        }
        sb.append("<|im_start|>user\n").append(userMessage).append("<|im_end|>\n")
        sb.append("<|im_start|>assistant\n")
        return sb.toString()
    }

    private fun extractSseDelta(jsonPayload: String): String {
        return try {
            val obj = JSONObject(jsonPayload)
            val choices = obj.optJSONArray("choices") ?: return ""
            if (choices.length() == 0) return ""
            val choice = choices.getJSONObject(0)
            choice.optJSONObject("delta")?.optString("content")
                ?: choice.optString("text", "")
        } catch (_: Exception) {
            ""
        }
    }
}
