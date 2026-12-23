package com.novamobile.app.ai

import com.novamobile.app.data.ChatMessage
import com.novamobile.app.keys.ApiKeyStore
import com.novamobile.app.keys.ApiProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

class CloudAiClient(private val keyStore: ApiKeyStore) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    private val providerPriority = listOf(
        ApiProvider.GROQ,
        ApiProvider.GEMINI,
        ApiProvider.OPENROUTER,
        ApiProvider.OPENAI,
        ApiProvider.XAI,
        ApiProvider.ANTHROPIC,
        ApiProvider.CLOUDFLARE
    )

    suspend fun generateWithFailover(
        systemPrompt: String,
        history: List<ChatMessage>,
        userMessage: String,
        maxTokens: Int
    ): Result<AiResponse> = withContext(Dispatchers.IO) {
        val errors = mutableListOf<String>()

        for (provider in providerPriority) {
            val keys = keyStore.getKeysInRotationOrder(provider)
            if (keys.isEmpty()) continue
            if (provider == ApiProvider.CLOUDFLARE && keyStore.cloudflareAccountId.isNullOrBlank()) continue

            for (key in keys) {
                val res = callSingleProvider(provider, key, systemPrompt, history, userMessage, maxTokens)
                if (res.isSuccess) {
                    val raw = res.getOrThrow()
                    val clean = TextSanitizer.sanitizeFinalText(raw)
                    if (!TextSanitizer.isCorrupted(clean)) {
                        return@withContext Result.success(
                            AiResponse(
                                text = clean,
                                providerLabel = "Cloud (${provider.displayName})",
                                isCorrupted = false
                            )
                        )
                    }
                } else {
                    val msg = res.exceptionOrNull()?.message ?: "error"
                    errors.add("${provider.displayName}: $msg")
                    keyStore.markKeyFailedAndRotate(provider)
                }
            }
        }

        Result.failure(IllegalStateException("All cloud keys exhausted: ${errors.take(3).joinToString(" | ")}"))
    }

    suspend fun testAllImportedKeys(): String = withContext(Dispatchers.IO) {
        val report = StringBuilder()
        var total = 0
        for (provider in ApiProvider.values()) {
            val keys = keyStore.getKeys(provider)
            for ((idx, key) in keys.withIndex()) {
                total++
                val masked = if (key.length > 10) "${key.take(6)}...${key.takeLast(4)}" else "***"
                val res = callSingleProvider(
                    provider = provider,
                    apiKey = key,
                    systemPrompt = "Reply with OK.",
                    history = emptyList(),
                    userMessage = "Ping",
                    maxTokens = 16
                )
                val status = if (res.isSuccess) "OK" else "FAIL (${res.exceptionOrNull()?.message?.take(42)})"
                report.append("${provider.displayName} #${idx + 1} ($masked): $status\n")
            }
        }
        if (total == 0) "No keys imported yet." else report.toString().trim()
    }

    private fun callSingleProvider(
        provider: ApiProvider,
        apiKey: String,
        systemPrompt: String,
        history: List<ChatMessage>,
        userMessage: String,
        maxTokens: Int
    ): Result<String> {
        return try {
            when (provider) {
                ApiProvider.GEMINI -> callGemini(apiKey, systemPrompt, history, userMessage, maxTokens)
                ApiProvider.GROQ -> callOpenAiCompatible(
                    url = "https://api.groq.com/openai/v1/chat/completions",
                    apiKey = apiKey,
                    model = "llama-3.1-8b-instant",
                    systemPrompt = systemPrompt,
                    history = history,
                    userMessage = userMessage,
                    maxTokens = maxTokens
                )
                ApiProvider.OPENROUTER -> callOpenAiCompatible(
                    url = "https://openrouter.ai/api/v1/chat/completions",
                    apiKey = apiKey,
                    model = "meta-llama/llama-3.1-8b-instruct:free",
                    systemPrompt = systemPrompt,
                    history = history,
                    userMessage = userMessage,
                    maxTokens = maxTokens
                )
                ApiProvider.OPENAI -> callOpenAiCompatible(
                    url = "https://api.openai.com/v1/chat/completions",
                    apiKey = apiKey,
                    model = "gpt-4o-mini",
                    systemPrompt = systemPrompt,
                    history = history,
                    userMessage = userMessage,
                    maxTokens = maxTokens
                )
                ApiProvider.XAI -> callOpenAiCompatible(
                    url = "https://api.x.ai/v1/chat/completions",
                    apiKey = apiKey,
                    model = "grok-2-latest",
                    systemPrompt = systemPrompt,
                    history = history,
                    userMessage = userMessage,
                    maxTokens = maxTokens
                )
                ApiProvider.ANTHROPIC -> callAnthropic(apiKey, systemPrompt, history, userMessage, maxTokens)
                ApiProvider.CLOUDFLARE -> callCloudflare(apiKey, systemPrompt, history, userMessage, maxTokens)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun callGemini(
        apiKey: String,
        systemPrompt: String,
        history: List<ChatMessage>,
        userMessage: String,
        maxTokens: Int
    ): Result<String> {
        val url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash:generateContent?key=$apiKey"
        val contents = JSONArray()
        history.filter { !it.isCorrupted }.takeLast(4).forEach { msg ->
            val role = if (msg.role == "assistant") "model" else "user"
            contents.put(
                JSONObject()
                    .put("role", role)
                    .put("parts", JSONArray().put(JSONObject().put("text", msg.content.take(500))))
            )
        }
        contents.put(
            JSONObject()
                .put("role", "user")
                .put("parts", JSONArray().put(JSONObject().put("text", userMessage)))
        )

        val payload = JSONObject().apply {
            put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))))
            put("contents", contents)
            put("generationConfig", JSONObject().put("maxOutputTokens", maxTokens).put("temperature", 0.65))
        }

        val req = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        client.newCall(req).execute().use { resp ->
            val bodyStr = resp.body?.bytes()?.toString(StandardCharsets.UTF_8).orEmpty()
            if (!resp.isSuccessful) return Result.failure(IllegalStateException("HTTP ${resp.code}"))
            val obj = JSONObject(bodyStr)
            val text = obj.optJSONArray("candidates")
                ?.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts")
                ?.optJSONObject(0)
                ?.optString("text")
                .orEmpty()
            return if (text.isNotBlank()) Result.success(text) else Result.failure(IllegalStateException("Empty reply"))
        }
    }

    private fun callOpenAiCompatible(
        url: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        history: List<ChatMessage>,
        userMessage: String,
        maxTokens: Int
    ): Result<String> {
        val messages = JSONArray()
        messages.put(JSONObject().put("role", "system").put("content", systemPrompt))
        history.filter { !it.isCorrupted }.takeLast(4).forEach { msg ->
            messages.put(JSONObject().put("role", msg.role).put("content", msg.content.take(500)))
        }
        messages.put(JSONObject().put("role", "user").put("content", userMessage))

        val payload = JSONObject().apply {
            put("model", model)
            put("messages", messages)
            put("max_tokens", maxTokens)
            put("temperature", 0.65)
        }

        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $apiKey")
            .header("HTTP-Referer", "https://novamobile.local")
            .header("X-Title", "Nova Mobile")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        client.newCall(req).execute().use { resp ->
            val bodyStr = resp.body?.bytes()?.toString(StandardCharsets.UTF_8).orEmpty()
            if (!resp.isSuccessful) return Result.failure(IllegalStateException("HTTP ${resp.code}"))
            val obj = JSONObject(bodyStr)
            val text = obj.optJSONArray("choices")
                ?.optJSONObject(0)
                ?.optJSONObject("message")
                ?.optString("content")
                .orEmpty()
            return if (text.isNotBlank()) Result.success(text) else Result.failure(IllegalStateException("Empty reply"))
        }
    }

    private fun callAnthropic(
        apiKey: String,
        systemPrompt: String,
        history: List<ChatMessage>,
        userMessage: String,
        maxTokens: Int
    ): Result<String> {
        val messages = JSONArray()
        history.filter { !it.isCorrupted }.takeLast(4).forEach { msg ->
            messages.put(JSONObject().put("role", msg.role).put("content", msg.content.take(500)))
        }
        messages.put(JSONObject().put("role", "user").put("content", userMessage))

        val payload = JSONObject().apply {
            put("model", "claude-3-5-haiku-latest")
            put("max_tokens", maxTokens)
            put("system", systemPrompt)
            put("messages", messages)
        }

        val req = Request.Builder()
            .url("https://api.anthropic.com/v1/messages")
            .header("x-api-key", apiKey)
            .header("anthropic-version", "2023-06-01")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        client.newCall(req).execute().use { resp ->
            val bodyStr = resp.body?.bytes()?.toString(StandardCharsets.UTF_8).orEmpty()
            if (!resp.isSuccessful) return Result.failure(IllegalStateException("HTTP ${resp.code}"))
            val obj = JSONObject(bodyStr)
            val text = obj.optJSONArray("content")
                ?.optJSONObject(0)
                ?.optString("text")
                .orEmpty()
            return if (text.isNotBlank()) Result.success(text) else Result.failure(IllegalStateException("Empty reply"))
        }
    }

    private fun callCloudflare(
        apiToken: String,
        systemPrompt: String,
        history: List<ChatMessage>,
        userMessage: String,
        maxTokens: Int
    ): Result<String> {
        val accountId = keyStore.cloudflareAccountId
            ?: return Result.failure(IllegalStateException("Missing Cloudflare Account ID"))
        val url = "https://api.cloudflare.com/client/v4/accounts/$accountId/ai/run/@cf/meta/llama-3.1-8b-instruct"
        val messages = JSONArray()
        messages.put(JSONObject().put("role", "system").put("content", systemPrompt))
        history.filter { !it.isCorrupted }.takeLast(4).forEach { msg ->
            messages.put(JSONObject().put("role", msg.role).put("content", msg.content.take(500)))
        }
        messages.put(JSONObject().put("role", "user").put("content", userMessage))

        val payload = JSONObject().apply {
            put("messages", messages)
            put("max_tokens", maxTokens)
        }

        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $apiToken")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        client.newCall(req).execute().use { resp ->
            val bodyStr = resp.body?.bytes()?.toString(StandardCharsets.UTF_8).orEmpty()
            if (!resp.isSuccessful) return Result.failure(IllegalStateException("HTTP ${resp.code}"))
            val obj = JSONObject(bodyStr)
            val text = obj.optJSONObject("result")?.optString("response").orEmpty()
            return if (text.isNotBlank()) Result.success(text) else Result.failure(IllegalStateException("Empty reply"))
        }
    }
}
