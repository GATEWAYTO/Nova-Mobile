package com.novamobile.app.ai

class RepetitionLoopBreaker {

    data class Result(
        val cleanText: String,
        val shouldStop: Boolean,
        val corrupted: Boolean,
        val reason: String? = null
    )

    private val buffer = StringBuilder()

    fun appendAndCheck(chunk: String): Result {
        if (chunk.isEmpty()) return Result(buffer.toString(), shouldStop = false, corrupted = false)
        buffer.append(chunk)
        val current = buffer.toString()

        if (current.count { it == '\uFFFD' } >= 4) {
            return Result(current.replace("\uFFFD", "").trim(), true, true, "UTF-8 corruption detected")
        }

        val charRunMatch = CHAR_REPEAT_REGEX.find(current)
        if (charRunMatch != null) {
            val trimmed = current.substring(0, charRunMatch.range.first).trim()
            return Result(trimmed, true, trimmed.length < 12, "Character repetition loop detected")
        }

        val tail = if (current.length > 180) current.substring(current.length - 180) else current
        for (unitLen in 2..28) {
            if (tail.length < unitLen * 4) continue
            val candidate = tail.substring(tail.length - unitLen)
            if (candidate.isBlank()) continue
            var repeats = 1
            var pos = tail.length - unitLen * 2
            while (pos >= 0 && tail.regionMatches(pos, candidate, 0, unitLen)) {
                repeats++
                pos -= unitLen
            }
            if (repeats >= 4) {
                val loopStartInFull = current.length - (unitLen * repeats)
                val trimmed = current.substring(0, loopStartInFull.coerceAtLeast(0)).trim()
                return Result(trimmed, true, trimmed.length < 12, "Phrase repetition loop detected")
            }
        }
        return Result(current, shouldStop = false, corrupted = false)
    }

    fun currentText(): String = buffer.toString()

    companion object {
        // Only catch runaway letter/digit loops (e.g. AAAAAAAAAA); allow code/markdown dividers like -------- or ========
        private val CHAR_REPEAT_REGEX = Regex("""([\p{L}\p{N}])\1{9,}""")
    }
}
