package com.novamobile.app

import com.novamobile.app.ai.RepetitionLoopBreaker
import com.novamobile.app.ai.Utf8StreamDecoder
import com.novamobile.app.keys.ApiKeyParser
import com.novamobile.app.keys.ApiProvider
import com.novamobile.app.visual.VisualExplainerDetector
import com.novamobile.app.voice.WakeWordMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class NovaCoreUnitTest {

    @Test
    fun wakeWord_acceptsOnlyStrictOpenNova() {
        assertTrue(WakeWordMatcher.matchStrict("OpenNova").triggered)
        assertTrue(WakeWordMatcher.matchStrict("open nova").triggered)
        val inline = WakeWordMatcher.matchStrict("Open Nova turn on flashlight")
        assertTrue(inline.triggered)
        assertEquals("turn on flashlight", inline.trailingCommand)

        // Strictly reject all other wake words / false positives
        assertFalse(WakeWordMatcher.matchStrict("Nova").triggered)
        assertFalse(WakeWordMatcher.matchStrict("Hey Nova").triggered)
        assertFalse(WakeWordMatcher.matchStrict("Mira").triggered)
        assertFalse(WakeWordMatcher.matchStrict("Mere Bete").triggered)
        assertFalse(WakeWordMatcher.matchStrict("Supernova explosion").triggered)
    }

    @Test
    fun apiKeyParser_autoClassifiesMessyBulkText() {
        val messy = """
            GEMINI_API_KEY=AIzaSyDummyGeminiKey1234567890ABCDEF
            Groq: gsk_DummyGroqKey1234567890abcdefghijk
            sk-or-v1-dummyopenrouterkey1234567890abcdef, sk-ant-api03-dummyanthropickey1234567890
            xai-dummyxaigrokkey1234567890abcdef
            OPENAI_API_KEY="sk-proj-dummyopenaikey1234567890abcdef"
            CLOUDFLARE_ACCOUNT_ID=0123456789abcdef0123456789abcdef
            CLOUDFLARE_API_TOKEN=cf_dummy_token_abcdefghijklmnopqrstuvwxyz12345
        """.trimIndent()

        val parsed = ApiKeyParser.parse(messy)
        assertEquals(1, parsed.keysByProvider[ApiProvider.GEMINI]?.size)
        assertEquals(1, parsed.keysByProvider[ApiProvider.GROQ]?.size)
        assertEquals(1, parsed.keysByProvider[ApiProvider.OPENROUTER]?.size)
        assertEquals(1, parsed.keysByProvider[ApiProvider.ANTHROPIC]?.size)
        assertEquals(1, parsed.keysByProvider[ApiProvider.XAI]?.size)
        assertEquals(1, parsed.keysByProvider[ApiProvider.OPENAI]?.size)
        assertEquals(1, parsed.keysByProvider[ApiProvider.CLOUDFLARE]?.size)
        assertEquals("0123456789abcdef0123456789abcdef", parsed.cloudflareAccountId)
    }

    @Test
    fun repetitionLoopBreaker_stopsRunawayLoops() {
        val breaker = RepetitionLoopBreaker()
        val r1 = breaker.appendAndCheck("Photosynthesis converts light into energy. ")
        assertFalse(r1.shouldStop)

        val r2 = breaker.appendAndCheck("AAAAAAAAAA")
        assertTrue(r2.shouldStop)
        assertEquals("Photosynthesis converts light into energy.", r2.cleanText)
    }

    @Test
    fun utf8StreamDecoder_preservesSplitHindiAndEmojis() {
        val original = "नमस्ते नोवा 🚀🔥"
        val bytes = original.toByteArray(StandardCharsets.UTF_8)
        val decoder = Utf8StreamDecoder()
        val out = StringBuilder()
        // Feed 1 byte at a time to simulate worst-case chunk splitting
        for (b in bytes) {
            out.append(decoder.decodeChunk(byteArrayOf(b), 1))
        }
        out.append(decoder.flush())
        assertEquals(original, out.toString())
    }

    @Test
    fun visualExplainerDetector_detectsAndExtractsCleanTopic() {
        assertTrue(VisualExplainerDetector.shouldFetchVisuals("Explain how a jet engine works"))
        assertEquals("jet engine", VisualExplainerDetector.extractTopic("Explain how a jet engine works"))

        assertTrue(VisualExplainerDetector.shouldFetchVisuals("Photosynthesis samjhao with photo"))
        assertEquals("photosynthesis", VisualExplainerDetector.extractTopic("Photosynthesis samjhao with photo"))
    }
}
