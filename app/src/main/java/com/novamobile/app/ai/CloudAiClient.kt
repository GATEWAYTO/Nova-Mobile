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
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    private val providerPriority = listOf(
        ApiProvider.GROQ, ApiProvider.GEMINI, ApiProvider.OPENROUTER,
        ApiProvider.OPENAI, ApiProvider.XAI, ApiProvider.ANTHROPIC, ApiProvider.CLOUDFLARE
    )

    suspend fun generateWithFailover(
        systemPrompt: String, history: List<ChatMessage>, userMessage: String, maxTokens: Int
    ): Result<AiResponse> = withContext(Dispatchers.IO) {
        val errors = mutableListOf<String>()
        for (provider in providerPriority) {
            val keys = keyStore.getKeysInRotationOrder(provider)
            if (keys.isEmpty()) continue
            if (provider == ApiProvider.CLOUDFLARE && keyStore.cloudflareAccountId.isNullOrBlank()) continue
            for (key in keys) {
                val res = callSingleProvider(provider, key, systemPrompt, history, userMessage, maxTokens)
                if (res.isSuccess) {
                    val clean = TextSanitizer.sanitizeFinalText(res.getOrThrow())
                    if (!TextSanitizer.isCorrupted(clean)) {
                        return@withContext Result.success(AiResponse(clean, "Cloud (${provider.displayName})"))
                    }
                } else {
                    errors.add("${provider.displayName}: ${res.exceptionOrNull()?.message ?: "error"}")
                    keyStore.markKeyFailedAndRotate(provider)
                }
            }
        }
        Result.failure(IllegalStateException("All cloud keys exhausted: ${errors.take(3).joinToString(" | ")}"))
    }

    suspend fun analyzeScreenImage(
        base64Jpeg: String, userQuestion: String, maxTokens: Int = 320
    ): Result<AiResponse> = withContext(Dispatchers.IO) {
        val prompt = "Look at this phone screenshot and answer the user's question clearly in 2-4 short sentences, matching the user's language (English, Hindi, or Hinglish). Identify any object, product, text, diagram, question, or error visible on screen. User question: $userQuestion"
        val errors = mutableListOf<String>()

        for (key in keyStore.getKeysInRotationOrder(ApiProvider.GEMINI)) {
            val res = callGeminiVision(key, prompt, base64Jpeg, maxTokens)
            if (res.isSuccess) {
                val clean = TextSanitizer.sanitizeFinalText(res.getOrThrow())
                if (!TextSanitizer.isCorrupted(clean)) return@withContext Result.success(AiResponse(clean, "Vision (Gemini)"))
            } else { errors.add("Gemini: ${res.exceptionOrNull()?.message}"); keyStore.markKeyFailedAndRotate(ApiProvider.GEMINI) }
        }
        for (key in keyStore.getKeysInRotationOrder(ApiProvider.GROQ)) {
            val res = callOpenAiVision("https://api.groq.com/openai/v1/chat/completions", key, "qwen/qwen3.8-27b", prompt, base64Jpeg, maxTokens)
            if (res.isSuccess) {
                val clean = TextSanitizer.sanitizeFinalText(res.getOrThrow())
                if (!TextSanitizer.isCorrupted(clean)) return@withContext Result.success(AiResponse(clean, "Vision (Groq)"))
            } else { errors.add("Groq: ${res.exceptionOrNull()?.message}"); keyStore.markKeyFailedAndRotate(ApiProvider.GROQ) }
        }
        for (key in keyStore.getKeysInRotationOrder(ApiProvider.OPENROUTER)) {
            val res = callOpenAiVision("https://openrouter.ai/api/v1/chat/completions", key, "nvidia/nemotron-3.5-super-vl:free", prompt, base64Jpeg, maxTokens)
            if (res.isSuccess) {
                val clean = TextSanitizer.sanitizeFinalText(res.getOrThrow())
                if (!TextSanitizer.isCorrupted(clean)) return@withContext Result.success(AiResponse(clean, "Vision (OpenRouter)"))
            } else { errors.add("OpenRouter: ${res.exceptionOrNull()?.message}"); keyStore.markKeyFailedAndRotate(ApiProvider.OPENROUTER) }
        }

        val detail = if (errors.isEmpty()) "Import a Gemini, Groq, or OpenRouter API key in Settings to enable screen analysis."
        else errors.take(3).joinToString(" | ")
        Result.failure(IllegalStateException(detail))
    }

    suspend fun analyzePdfDocument(
        base64Pdf: String,
        fileName: String,
        userQuestion: String,
        maxTokens: Int = 1024
    ): Result<AiResponse> = withContext(Dispatchers.IO) {
        val prompt = "Read this attached PDF document ($fileName) and answer the user's request clearly, matching the user's language (English, Hindi, or Hinglish). Request: $userQuestion"
        val errors = mutableListOf<String>()

        for (key in keyStore.getKeysInRotationOrder(ApiProvider.GEMINI)) {
            val res = callGeminiInlineDoc(key, "application/pdf", base64Pdf, prompt, maxTokens)
            if (res.isSuccess) {
                val clean = TextSanitizer.sanitizeFinalText(res.getOrThrow())
                if (!TextSanitizer.isCorrupted(clean)) {
                    return@withContext Result.success(AiResponse(clean, "PDF (Gemini)"))
                }
            } else {
                errors.add("Gemini: ${res.exceptionOrNull()?.message}")
                keyStore.markKeyFailedAndRotate(ApiProvider.GEMINI)
            }
        }
        val detail = if (errors.isEmpty()) {
            "This PDF looks scanned/image-only. Import a Gemini API key in Settings to analyze scanned PDFs."
        } else {
            errors.take(3).joinToString(" | ")
        }
        Result.failure(IllegalStateException(detail))
    }

    private fun callGeminiInlineDoc(apiKey: String, mimeType: String, base64Data: String, prompt: String, maxTokens: Int): Result<String> {
        return try {
            val url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent?key=$apiKey"
            val parts = JSONArray()
                .put(JSONObject().put("inlineData", JSONObject().put("mimeType", mimeType).put("data", base64Data)))
                .put(JSONObject().put("text", prompt))
            val payload = JSONObject()
                .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
                .put("generationConfig", JSONObject().put("maxOutputTokens", maxTokens))
            val req = Request.Builder().url(url).post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
            client.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.bytes()?.toString(StandardCharsets.UTF_8).orEmpty()
                if (!resp.isSuccessful) return Result.failure(IllegalStateException("HTTP ${resp.code}"))
                val text = JSONObject(bodyStr).optJSONArray("candidates")?.optJSONObject(0)
                    ?.optJSONObject("content")?.optJSONArray("parts")?.optJSONObject(0)?.optString("text").orEmpty()
                if (text.isNotBlank()) Result.success(text) else Result.failure(IllegalStateException("Empty reply"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun testAllImportedKeys(): String = withContext(Dispatchers.IO) {
        val report = StringBuilder()
        var total = 0
        for (provider in ApiProvider.values()) {
            val keys = keyStore.getKeys(provider)
            for ((idx, key) in keys.withIndex()) {
                total++
                val masked = if (key.length > 10) "${key.take(6)}...${key.takeLast(10)}" else "***"
                val res = callSingleProvider(provider, key, "Reply with OK.", emptyList(), "Ping", 16)
                val status = if (res.isSuccess) "OK" else "FAIL (${res.exceptionOrNull()?.message?.take(42)})"
                report.append("${provider.displayName} #${idx + 1} ($masked): $status\n")
            }
        }
        if (total == 0) "No keys imported yet." else report.toString().trim()
    }

    private fun callSingleProvider(
        provider: ApiProvider, apiKey: String, systemPrompt: String,
        history: List<ChatMessage>, userMessage: String, maxTokens: Int
    ): Result<String> = try {
        when (provider) {
            ApiProvider.GEMINI -> callGemini(apiKey, systemPrompt, history, userMessage, maxTokens)
            ApiProvider.GROQ -> callOpenAiCompatible("https://api.groq.com/openai/v1/chat/completions", apiKey, "llama-3.1-8b-instant", systemPrompt, history, userMessage, maxTokens)
            ApiProvider.OPENROUTER -> callOpenAiCompatible("https://openrouter.ai/api/v1/chat/completions", apiKey, "meta-llama/llama-3.1-8b-instruct:free", systemPrompt, history, userMessage, maxTokens)
            ApiProvider.OPENAI -> callOpenAiCompatible("https://api.openai.com/v1/chat/completions", apiKey, "gpt-4o-mini", systemPrompt, history, userMessage, maxTokens)
            ApiProvider.XAI -> callOpenAiCompatible("https://api.x.ai/v1/chat/completions", apiKey, "grok-2-latest", systemPrompt, history, userMessage, maxTokens)
            ApiProvider.ANTHROPIC -> callAnthropic(apiKey, systemPrompt, history, userMessage, maxTokens)
            ApiProvider.CLOUDFLARE -> callCloudflare(apiKey, systemPrompt, history, userMessage, maxTokens)
        }
    } catch (e: Exception) { Result.failure(e) }

    private fun callGemini(apiKey: String, systemPrompt: String, history: List<ChatMessage>, userMessage: String, maxTokens: Int): Result<String> {
        val url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent?key=$apiKey"
        val contents = JSONArray()
        history.filter { !it.isCorrupted }.takeLast(10).forEach { msg ->
            contents.put(JSONObject().put("role", if (msg.role == "assistant") "model" else "user")
                .put("parts", JSONArray().put(JSONObject().put("text", msg.content.take(500)))))
        }
        contents.put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", userMessage))))
        val payload = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))))
            .put("contents", contents)
            .put("generationConfig", JSONObject().put("maxOutputTokens", maxTokens))
        val req = Request.Builder().url(url).post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
        client.newCall(req).execute().use { resp ->
            val bodyStr = resp.body?.bytes()?.toString(StandardCharsets.UTF_8).orEmpty()
            if (!resp.isSuccessful) return Result.failure(IllegalStateException("HTTP ${resp.code}"))
            val text = JSONObject(bodyStr).optJSONArray("candidates")?.optJSONObject(0)
                ?.optJSONObject("content")?.optJSONArray("parts")?.optJSONObject(0)?.optString("text").orEmpty()
            return if (text.isNotBlank()) Result.success(text) else Result.failure(IllegalStateException("Empty reply"))
        }
    }

    private fun callGeminiVision(apiKey: String, prompt: String, base64Jpeg: String, maxTokens: Int): Result<String> {
        return try {
            val url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent?key=$apiKey"
            val parts = JSONArray()
                .put(JSONObject().put("text", prompt))
                .put(JSONObject().put("inlineData", JSONObject().put("mimeType", "image/jpeg").put("data", base64Jpeg)))
            val payload = JSONObject()
                .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
                .put("generationConfig", JSONObject().put("maxOutputTokens", maxTokens))
            val req = Request.Builder().url(url).post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
            client.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.bytes()?.toString(StandardCharsets.UTF_8).orEmpty()
                if (!resp.isSuccessful) return Result.failure(IllegalStateException("HTTP ${resp.code}"))
                val text = JSONObject(bodyStr).optJSONArray("candidates")?.optJSONObject(0)
                    ?.optJSONObject("content")?.optJSONArray("parts")?.optJSONObject(0)?.optString("text").orEmpty()
                if (text.isNotBlank()) Result.success(text) else Result.failure(IllegalStateException("Empty reply"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun callOpenAiVision(url: String, apiKey: String, model: String, prompt: String, base64Jpeg: String, maxTokens: Int): Result<String> {
        return try {
            val contentArr = JSONArray()
                .put(JSONObject().put("type", "text").put("text", prompt))
                .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$base64Jpeg")))
            val payload = JSONObject().put("model", model)
                .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", contentArr)))
                .put("max_tokens", maxTokens)
            val req = Request.Builder().url(url).header("Authorization", "Bearer $apiKey")
                .header("HTTP-Referer", "https://novamobile.local").header("X-Title", "Nova Mobile")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
            client.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.bytes()?.toString(StandardCharsets.UTF_8).orEmpty()
                if (!resp.isSuccessful) return Result.failure(IllegalStateException("HTTP ${resp.code}"))
                val text = JSONObject(bodyStr).optJSONArray("choices")?.optJSONObject(0)
                    ?.optJSONObject("message")?.optString("content").orEmpty()
                if (text.isNotBlank()) Result.success(text) else Result.failure(IllegalStateException("Empty reply"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun callOpenAiCompatible(url: String, apiKey: String, model: String, systemPrompt: String, history: List<ChatMessage>, userMessage: String, maxTokens: Int): Result<String> {
        val messages = JSONArray().put(JSONObject().put("role", "system").put("content", systemPrompt))
        history.filter { !it.isCorrupted }.takeLast(10).forEach { msg ->
            messages.put(JSONObject().put("role", msg.role).put("content", msg.content.take(500)))
        }
        messages.put(JSONObject().put("role", "user").put("content", userMessage))
        val payload = JSONObject().put("model", model).put("messages", messages).put("max_tokens", maxTokens).put("temperature", 0.65)
        val req = Request.Builder().url(url).header("Authorization", "Bearer $apiKey")
            .header("HTTP-Referer", "https://novamobile.local").header("X-Title", "Nova Mobile")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
        client.newCall(req).execute().use { resp ->
            val bodyStr = resp.body?.bytes()?.toString(StandardCharsets.UTF_8).orEmpty()
            if (!resp.isSuccessful) return Result.failure(IllegalStateException("HTTP ${resp.code}"))
            val text = JSONObject(bodyStr).optJSONArray("choices")?.optJSONObject(0)
                ?.optJSONObject("message")?.optString("content").orEmpty()
            return if (text.isNotBlank()) Result.success(text) else Result.failure(IllegalStateException("Empty reply"))
        }
    }

    private fun callAnthropic(apiKey: String, systemPrompt: String, history: List<ChatMessage>, userMessage: String, maxTokens: Int): Result<String> {
        val messages = JSONArray()
        history.filter { !it.isCorrupted }.takeLast(10).forEach { msg ->
            messages.put(JSONObject().put("role", msg.role).put("content", msg.content.take(500)))
        }
        messages.put(JSONObject().put("role", "user").put("content", userMessage))
        val payload = JSONObject().put("model", "claude-3-5-haiku-latest").put("max_tokens", maxTokens).put("system", systemPrompt).put("messages", messages)
        val req = Request.Builder().url("https://api.anthropic.com/v1/messages")
            .header("x-api-key", apiKey).header("anthropic-version", "2023-06-01")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
        client.newCall(req).execute().use { resp ->
            val bodyStr = resp.body?.bytes()?.toString(StandardCharsets.UTF_8).orEmpty()
            if (!resp.isSuccessful) return Result.failure(IllegalStateException("HTTP ${resp.code}"))
            val text = JSONObject(bodyStr).optJSONArray("content")?.optJSONObject(0)?.optString("text").orEmpty()
            return if (text.isNotBlank()) Result.success(text) else Result.failure(IllegalStateException("Empty reply"))
        }
    }

    private fun callCloudflare(apiToken: String, systemPrompt: String, history: List<ChatMessage>, userMessage: String, maxTokens: Int): Result<String> {
        val accountId = keyStore.cloudflareAccountId ?: return Result.failure(IllegalStateException("Missing Cloudflare Account ID"))
        val url = "https://api.cloudflare.com/client/v4/accounts/$accountId/ai/run/@cf/meta/llama-3.1-8b-instruct"
        val messages = JSONArray().put(JSONObject().put("role", "system").put("content", systemPrompt))
        history.filter { !it.isCorrupted }.takeLast(10).forEach { msg ->
            messages.put(JSONObject().put("role", msg.role).put("content", msg.content.take(500)))
        }
        messages.put(JSONObject().put("role", "user").put("content", userMessage))
        val payload = JSONObject().put("messages", messages).put("max_tokens", maxTokens)
        val req = Request.Builder().url(url).header("Authorization", "Bearer $apiToken")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
        client.newCall(req).execute().use { resp ->
            val bodyStr = resp.body?.bytes()?.toString(StandardCharsets.UTF_8).orEmpty()
            if (!resp.isSuccessful) return Result.failure(IllegalStateException("HTTP ${resp.code}"))
            val text = JSONObject(bodyStr).optJSONObject("result")?.optString("response").orEmpty()
            return if (text.isNotBlank()) Result.success(text) else Result.failure(IllegalStateException("Empty reply"))
        }
    }
}
