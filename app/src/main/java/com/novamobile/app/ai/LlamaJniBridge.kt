package com.novamobile.app.ai

/**
 * Lightweight JNI bridge for on-device llama.cpp execution (CPU-only, 2 GB RAM safe).
 * Gracefully degrades to local llama-server / Ollama endpoint if libnova_llama.so is not bundled.
 */
object LlamaJniBridge {

    interface TokenByteCallback {
        fun onTokenBytes(bytes: ByteArray): Boolean
    }

    @Volatile
    var isNativeAvailable: Boolean = false
        private set

    init {
        try {
            System.loadLibrary("nova_llama")
            isNativeAvailable = true
        } catch (_: UnsatisfiedLinkError) {
            isNativeAvailable = false
        }
    }

    external fun nativeLoadModel(
        modelPath: String,
        nCtx: Int,
        nBatch: Int,
        nThreads: Int,
        useMmap: Boolean,
        useMlock: Boolean
    ): Boolean

    external fun nativeGenerate(
        prompt: String,
        maxTokens: Int,
        repeatPenalty: Float,
        frequencyPenalty: Float,
        presencePenalty: Float,
        topP: Float,
        callback: TokenByteCallback?
    ): String

    external fun nativeRequestStop()
    external fun nativeUnloadModel()
}
