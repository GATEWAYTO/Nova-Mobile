package com.k2fsa.sherpa.onnx

import android.content.res.AssetManager

/**
 * Compile-time placeholder matching k2-fsa/sherpa-onnx v2.0.4 Kotlin TTS API.
 * Replaced automatically with the official upstream v2.0.4 Tts.kt + arm64-v8a .so libs
 * during GitHub Actions build.
 */
data class OfflineTtsVitsModelConfig(
    var model: String = "",
    var lexicon: String = "",
    var tokens: String = "",
    var dataDir: String = "",
    var dictDir: String = "",
    var noiseScale: Float = 0.667f,
    var noiseScaleW: Float = 0.8f,
    var lengthScale: Float = 1.0f,
)

data class OfflineTtsKokoroModelConfig(
    var model: String = "",
    var voices: String = "",
    var tokens: String = "",
    var dataDir: String = "",
    var lengthScale: Float = 1.0f,
    var dictDir: String = "",
    var lexicon: String = "",
    var lang: String = "",
)

data class OfflineTtsModelConfig(
    var vits: OfflineTtsVitsModelConfig = OfflineTtsVitsModelConfig(),
    var numThreads: Int = 1,
    var debug: Boolean = false,
    var provider: String = "cpu",
    var kokoro: OfflineTtsKokoroModelConfig = OfflineTtsKokoroModelConfig(),
)

data class OfflineTtsConfig(
    var model: OfflineTtsModelConfig = OfflineTtsModelConfig(),
    var ruleFsts: String = "",
    var ruleFars: String = "",
    var maxNumSentences: Int = 1,
    var silenceScale: Float = 0.2f,
)

class GeneratedAudio(
    val samples: FloatArray,
    val sampleRate: Int,
)

class OfflineTts(
    assetManager: AssetManager? = null,
    config: OfflineTtsConfig,
) {
    fun generate(text: String, sid: Int = 0, speed: Float = 1.0f): GeneratedAudio =
        GeneratedAudio(FloatArray(0), 22050)

    fun release() {}
}
