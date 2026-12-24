package com.novamobile.app.voice

import java.util.Locale

/**
 * Dual-language offline wake-word matcher for "Wake Up" and "Uth Jao".
 * Expanded phonetic/partial variants so shouted or noisy captures still trigger reliably.
 */
object WakeWordMatcher {
    data class MatchResult(val triggered: Boolean, val trailingCommand: String = "")

    private val WAKE_PHRASE_REGEX = Regex(
        """(?i)(?:^|\s)(wake\s*up|wakeup|wake\s*ap|wek\s*up|wekap|wait\s*up|wake\s*of|वेक\s*अप|वैक\s*अप|वेकअप|uth\s*jao|uthjao|ooth\s*jao|oot\s*jao|ut\s*jao|utho|ut\s*ho|utha\s*jao|उठ\s*जाओ|उठजाओ|उठो|उथ\s*जाओ)(?:\s+(.+))?$"""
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
