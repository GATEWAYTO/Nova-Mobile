package com.novamobile.app.voice

/**
 * STRICT single wake-word matcher.
 * ONLY "OpenNova" ("opennova" or "open nova") is accepted.
 * Rejects "Nova", "Hey Nova", "Mira", "Mere Bete", "Supernova", etc.
 */
object WakeWordMatcher {

    data class MatchResult(
        val triggered: Boolean,
        val trailingCommand: String = ""
    )

    private val STRICT_OPEN_NOVA_REGEX = Regex("""(?i)(?:^|\s)(open\s*nova)(?:\s+(.+))?$""")

    fun matchStrict(transcript: String): MatchResult {
        val cleaned = transcript
            .lowercase()
            .replace(Regex("""[^\p{L}\p{N}\s]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()

        if (cleaned.isEmpty()) return MatchResult(false)

        val match = STRICT_OPEN_NOVA_REGEX.find(cleaned) ?: return MatchResult(false)
        val trailing = match.groupValues.getOrNull(2)?.trim().orEmpty()
        return MatchResult(triggered = true, trailingCommand = trailing)
    }
}
