package com.novamobile.app.visual

object ScreenExplainDetector {

    private val SCREEN_TRIGGERS = listOf(
        "what is this", "what's this", "whats this",
        "tell me what is this", "tell me what this is",
        "explain this screen", "explain my screen", "explain screen",
        "what is on my screen", "what's on my screen", "whats on my screen",
        "what is on the screen", "read my screen", "read this screen",
        "analyze this screen", "analyse this screen", "analyze my screen",
        "describe this", "identify this", "who is this", "solve this",
        "explain using the image", "explain using this image", "explain this image",
        "explain the image", "explain this photo", "explain this error",
        "explain this question", "translate this screen", "translate my screen",
        "ye kya hai", "yeh kya hai", "kya hai ye", "kya hai yeh",
        "screen par kya hai", "screen pe kya hai", "screen dekho",
        "ise samjhao", "isko samjhao", "is photo ko samjhao", "is image ko samjhao"
    )

    fun isScreenQuery(rawQuery: String): Boolean {
        val normalized = rawQuery
            .lowercase()
            .replace(Regex("""[?!.,:;'"`]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
        if (normalized.isEmpty()) return false
        if (normalized == "explain this" || normalized == "what this") return true
        return SCREEN_TRIGGERS.any { normalized.contains(it) }
    }
}
