package com.novamobile.app.data

object HistoryMemoryRecall {

    private val STOPWORDS = setOf(
        "the", "and", "for", "that", "this", "with", "from", "have", "what", "when",
        "where", "which", "who", "how", "why", "are", "was", "were", "will", "would",
        "could", "should", "can", "you", "your", "about", "into", "please", "tell",
        "give", "make", "need", "want", "hai", "hain", "kya", "kaise", "mera", "meri",
        "mere", "mujhe", "batao", "karo", "mein", "aur", "nahi", "tha", "thi"
    )

    fun extractKeywords(query: String): Set<String> {
        return query.lowercase()
            .replace(Regex("""[^\p{L}\p{N}\s]"""), " ")
            .split(Regex("""\s+"""))
            .filter { it.length >= 3 && it !in STOPWORDS }
            .toSet()
    }

    /**
     * Ranks older messages from the single continuous chat history by keyword overlap
     * with the current user query, excluding messages already present in the recent window.
     */
    fun rankRelevantMessages(
        query: String,
        allOlderMessages: List<ChatMessage>,
        excludeIds: Set<Long>,
        limit: Int = 4
    ): List<ChatMessage> {
        val keywords = extractKeywords(query)
        if (keywords.isEmpty() || allOlderMessages.isEmpty()) return emptyList()

        val scored = mutableListOf<Pair<Int, ChatMessage>>()
        for (msg in allOlderMessages) {
            if (msg.isCorrupted || msg.id in excludeIds || msg.content.isBlank()) continue
            val lower = msg.content.lowercase()
            var hits = 0
            for (kw in keywords) {
                if (lower.contains(kw)) hits++
            }
            if (hits > 0) {
                scored.add(hits to msg)
            }
        }

        return scored
            .sortedWith(compareByDescending<Pair<Int, ChatMessage>> { it.first }.thenByDescending { it.second.timestamp })
            .take(limit)
            .map { it.second }
            .sortedBy { it.timestamp }
    }

    fun formatMemoryBlock(recalled: List<ChatMessage>, maxCharsPerMsg: Int = 180): String {
        if (recalled.isEmpty()) return ""
        val sb = StringBuilder("\n\nRelevant earlier conversation memory:")
        for (m in recalled) {
            val tag = if (m.role == "user") "User" else "Nova"
            val snippet = m.content.replace("\n", " ").trim().take(maxCharsPerMsg)
            sb.append("\n- ").append(tag).append(": ").append(snippet)
        }
        return sb.toString()
    }
}
