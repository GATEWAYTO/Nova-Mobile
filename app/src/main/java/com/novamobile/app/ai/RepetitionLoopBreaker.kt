package com.novamobile.app.ai

/**
 * Live repetition-loop breaker designed for 0.5B quantized local models.
 * Stops generation early if repeated characters (e.g. AAAAAAAA) or repeated n-gram loops occur.
 */
class RepetitionLoopBreaker {

    data class Result(
        val cleanText: String,
        val shouldStop: Boolean,
        val corrupted: Boolean,
        val reason: String? = null
    )

    private val buffer = StringBuilder()

    fun appendAndCheck(chunk: String): Result {
        if (chunk.isEmpty()) {
            return Result(buffer.toString(), shouldStop = false, corrupted = false)
        }
        buffer.append(chunk)
        val current = buffer.toString()

        // 1. Excessive UTF-8 replacement characters
        if (current.count { it == '\uFFFD' } >= 4) {
            return Result(
                cleanText = current.replace("\uFFFD", "").trim(),
                shouldStop = true,
                corrupted = true,
                reason = "UTF-8 corruption detected"
            )
        }

        // 2. Same non-whitespace character repeated >= 8 times in a row (e.g., AAAAAAAA)
        val charRunMatch = CHAR_REPEAT_REGEX.find(current)
        if (charRunMatch != null) {
            val trimmed = current.substring(0, charRunMatch.range.first).trim()
            return Result(
                cleanText = trimmed,
                shouldStop = true,
                corrupted = trimmed.length < 12,
                reason = "Character repetition loop detected"
            )
        }

        // 3. Repeated short phrase/token tail (2..28 chars repeated >= 4 times consecutively)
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
                return Result(
                    cleanText = trimmed,
                    shouldStop = true,
                    corrupted = trimmed.length < 12,
                    reason = "Phrase repetition loop detected"
                )
            }
        }

        return Result(current, shouldStop = false, corrupted = false)
    }

    fun currentText(): String = buffer.toString()

    companion object {
        private val CHAR_REPEAT_REGEX = Regex("""([^\s])\1{7,}""")
    }
}
