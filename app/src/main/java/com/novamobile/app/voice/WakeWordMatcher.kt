package com.novamobile.app.voice

import java.util.Locale

/**
 * Dual-language offline wake-word matcher for "Wake Up" and "Uth Jao".
 * Supports English, Romanized Hinglish, and Hindi Devanagari transcripts from both
 * Indian English and Hindi Vosk packs.
 */
object WakeWordMatcher {
    data class MatchResult(val triggered: Boolean, val trailingCommand: String = "")

    private val WAKE_PHRASE_REGEX = Regex(
        """(?i)(?:^|\s)(wake\s*up|wakeup|वेक\s*अप|वैक\s*अप|uth\s*jao|uthjao|ooth\s*jao|oot\s*jao|utho|उठ\s*जाओ|उठजाओ|उठो)(?:\s+(.+))?$"""
    )

    fun matchStrict(transcript: String): MatchResult {
        val cleaned = transcript.lowercase(Locale.ROOT)
            .replace(Regex("""[^\p{L}\p{M}\p{N}\s]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
        if (cleaned.isEmpty()) return MatchResult(false)
        val match = WAKE_PHRASE_REGEX.find(cleaned) ?: return MatchResult(false)
        return MatchResult(true, match.groupValues.getOrNull(2)?.trim().orEmpty())
    }
}
