package com.novamobile.app.ai

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharsetDecoder
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * Incremental UTF-8 decoder that buffers split multi-byte sequences (e.g. Hindi Devanagari
 * 3-byte UTF-8 characters and 4-byte emojis) across streamed chunks so mojibake never occurs.
 */
class Utf8StreamDecoder {
    private val decoder: CharsetDecoder = StandardCharsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)

    private var leftover = ByteArray(0)

    fun decodeChunk(bytes: ByteArray, length: Int = bytes.size): String {
        if (length <= 0) return ""
        val combined = ByteArray(leftover.size + length)
        if (leftover.isNotEmpty()) {
            System.arraycopy(leftover, 0, combined, 0, leftover.size)
        }
        System.arraycopy(bytes, 0, combined, leftover.size, length)

        val inBuf = ByteBuffer.wrap(combined)
        val outBuf = CharBuffer.allocate(combined.size * 2 + 8)
        decoder.decode(inBuf, outBuf, false)
        outBuf.flip()

        leftover = if (inBuf.hasRemaining()) {
            ByteArray(inBuf.remaining()).also { inBuf.get(it) }
        } else {
            ByteArray(0)
        }
        return outBuf.toString()
    }

    fun flush(): String {
        val inBuf = ByteBuffer.wrap(leftover)
        val outBuf = CharBuffer.allocate(leftover.size * 2 + 8)
        decoder.decode(inBuf, outBuf, true)
        decoder.flush(outBuf)
        outBuf.flip()
        leftover = ByteArray(0)
        decoder.reset()
        return outBuf.toString()
    }
}

object TextSanitizer {
    fun sanitizeFinalText(text: String): String {
        return text
            .replace("\u0000", "")
            .replace("\r\n", "\n")
            .trim()
    }

    fun isCorrupted(text: String): Boolean {
        if (text.isBlank()) return true
        val replacementCount = text.count { it == '\uFFFD' }
        if (replacementCount >= 4) return true
        if (text.length >= 24 && replacementCount.toFloat() / text.length > 0.15f) return true
        return false
    }
}
