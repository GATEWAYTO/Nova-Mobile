package com.novamobile.app.visual

object VisualExplainerDetector {
    private val VISUAL_TRIGGERS = listOf(
        "explain", "teach", "how does", "how do", "how is", "what is", "what are",
        "show me", "diagram", "photo", "picture", "image", "visual", "illustrate",
        "structure of", "anatomy", "working of", "parts of",
        "samjhao", "samjha", "dikhao", "dikha", "tasveer", "chitra", "kya hota", "kaise kaam"
    )

    private val STRIP_PHRASES = listOf(
        "explain how a", "explain how an", "explain how", "explain what is", "explain",
        "teach me about", "teach me", "show me a", "show me an", "show me",
        "using the image", "using this image", "using an image", "using image",
        "using the photo", "using this photo", "using a photo", "using photo",
        "from the image", "in the image", "with the image", "with the photo",
        "with photo", "with photos", "with diagram", "with picture", "with image",
        "diagram of", "picture of", "photo of", "image of", "structure of",
        "how does a", "how does an", "how does", "how do", "what is a", "what is an", "what is",
        "samjhao", "samjha do", "dikhao", "tasveer", "chitra", "works", "work",
        "please", "mujhe", "batao", "ke bare mein", "ki", "ka"
    )

    fun shouldFetchVisuals(query: String): Boolean {
        val lower = query.lowercase().trim()
        if (lower.length < 4) return false
        return VISUAL_TRIGGERS.any { lower.contains(it) }
    }

    fun extractTopic(query: String): String {
        var cleaned = query.lowercase()
            .replace(Regex("""[?!.,:;()"']"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
        for (phrase in STRIP_PHRASES) {
            cleaned = cleaned.replace(Regex("""\b${Regex.escape(phrase)}\b"""), " ")
        }
        cleaned = cleaned.replace(Regex("""\s+"""), " ").trim()
        return if (cleaned.length >= 2) cleaned.take(64) else ""
    }
}
