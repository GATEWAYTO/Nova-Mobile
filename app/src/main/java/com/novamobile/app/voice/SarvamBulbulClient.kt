package com.novamobile.app.voice

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Lightweight REST client for Sarvam AI Bulbul TTS (bulbul:v4-flash & bulbul:v3).
 * Uses the verified REST contract (`POST https://api.sarvam.ai/text-to-speech`, `language_code`).
 * Never takes priority unless explicitly selected in Settings; drops back automatically
 * to Local Sherpa-ONNX / Android TTS if offline or credits run out.
 */
object SarvamBulbulClient {

    const val MODEL_V4_FLASH = "bulbul:v4-flash"
    const val MODEL_V3 = "bulbul:v3"
    private const val ENDPOINT = "https://api.sarvam.ai/text-to-speech"

    val V4_FLASH_SPEAKERS = listOf(
        "shubh_enhi_ads" to "Shubh (Hinglish Natural Male — Default v4)",
        "aparna_hi_customer" to "Aparna (Hindi/Hinglish Conversational)",
        "simran_en_customer" to "Simran (Indian English / Hinglish Female)",
        "ishita_hi_devotional" to "Ishita (Warm Hindi Female)",
        "shubh_en_recovery" to "Shubh (Clear Indian English Male)"
    )

    val V3_SPEAKERS = listOf(
        "shubh" to "Shubh (Male — Balanced)",
        "priya" to "Priya (Female — Clear)",
        "ishita" to "Ishita (Female — Warm)",
        "mani" to "Mani (Male — Clear)",
        "roopa" to "Roopa (Female)",
        "rahul" to "Rahul (Male)",
        "rohan" to "Rohan (Male)",
        "pooja" to "Pooja (Female)"
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    fun speakersForModel(model: String): List<Pair<String, String>> =
        if (model == MODEL_V3) V3_SPEAKERS else V4_FLASH_SPEAKERS

    fun defaultSpeakerForModel(model: String): String =
        if (model == MODEL_V3) "shubh" else "shubh_enhi_ads"

    fun resolveValidSpeaker(model: String, requestedSpeaker: String?): String {
        val valid = speakersForModel(model).map { it.first }
        return if (!requestedSpeaker.isNullOrBlank() && requestedSpeaker in valid) {
            requestedSpeaker
        } else {
            defaultSpeakerForModel(model)
        }
    }

    fun detectLanguageCode(text: String): String =
        if (text.any { it in '\u0900'..'\u097F' }) "hi-IN" else "en-IN"

    fun buildRequestJson(
        text: String,
        model: String,
        speaker: String,
        pace: Double,
        pitch: Double,
        loudness: Double
    ): JSONObject {
        val safeModel = if (model == MODEL_V3) MODEL_V3 else MODEL_V4_FLASH
        val safeSpeaker = resolveValidSpeaker(safeModel, speaker)
        val trimmed = text.replace(Regex("[*_`#]"), " ").replace(Regex("\\s+"), " ").trim().take(2450)
        return JSONObject().apply {
            put("text", trimmed)
            put("language_code", detectLanguageCode(trimmed))
            put("model", safeModel)
            put("speaker", safeSpeaker)
            put("pace", pace.coerceIn(0.5, 2.0))
            put("pitch", pitch.coerceIn(-0.5, 0.5))
            put("loudness", loudness.coerceIn(0.1, 2.5))
            put("speech_sample_rate", 22050)
            put("output_audio_codec", "wav")
            put("enable_preprocessing", true)
        }
    }

    suspend fun synthesizeWavBytes(
        apiKey: String,
        text: String,
        model: String,
        speaker: String,
        pace: Double = 1.0,
        pitch: Double = 0.0,
        loudness: Double = 1.0
    ): Result<ByteArray> = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Sarvam API key is not set."))
        }
        val payload = buildRequestJson(text, model, speaker, pace, pitch, loudness)
        if (payload.optString("text").isBlank()) {
            return@withContext Result.failure(IllegalStateException("Empty text for speech synthesis."))
        }

        try {
            val req = Request.Builder()
                .url(ENDPOINT)
                .header("api-subscription-key", cleanKey)
                .header("Content-Type", "application/json")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            client.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(
                        IllegalStateException("Sarvam HTTP ${resp.code}: ${bodyStr.take(180)}")
                    )
                }
                val json = JSONObject(bodyStr)
                val audios = json.optJSONArray("audios")
                val b64 = audios?.optString(0).orEmpty()
                if (b64.isBlank()) {
                    return@withContext Result.failure(IllegalStateException("Sarvam response contained no audio."))
                }
                val wavBytes = Base64.decode(b64, Base64.DEFAULT)
                Result.success(wavBytes)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
