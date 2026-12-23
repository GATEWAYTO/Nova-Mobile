package com.novamobile.app.ai

import com.novamobile.app.files.GeneratedFile
import com.novamobile.app.visual.VisualPhoto

data class LlamaSafetyConfig(
    val nCtx: Int = 1024,
    val nBatch: Int = 128,
    val nThreads: Int = Runtime.getRuntime().availableProcessors().coerceIn(1, 4),
    val useMmap: Boolean = true,
    val useMlock: Boolean = false,
    val repeatPenalty: Float = 1.15f,
    val frequencyPenalty: Float = 0.35f,
    val presencePenalty: Float = 0.25f,
    val topP: Float = 0.9f,
    val maxTokens: Int = 256
) {
    fun clamped(): LlamaSafetyConfig = copy(
        nCtx = nCtx.coerceIn(512, 2048),
        nBatch = nBatch.coerceIn(32, 128),
        nThreads = nThreads.coerceIn(1, 4),
        useMmap = true,
        useMlock = false
    )
}

data class AiResponse(
    val text: String,
    val providerLabel: String,
    val photos: List<VisualPhoto> = emptyList(),
    val files: List<GeneratedFile> = emptyList(),
    val isCorrupted: Boolean = false
)
