package com.novamobile.app

import com.novamobile.app.ai.RepetitionLoopBreaker
import com.novamobile.app.ai.Utf8StreamDecoder
import com.novamobile.app.data.ChatMessage
import com.novamobile.app.data.HistoryMemoryRecall
import com.novamobile.app.data.LocalAiModelOption
import com.novamobile.app.voice.VoskModelOption
import com.novamobile.app.files.GeneratedFileParser
import com.novamobile.app.automation.MultiStepAgentDetector
import com.novamobile.app.automation.SmtpEmailSender
import com.novamobile.app.automation.VoiceAgentController
import com.novamobile.app.files.ZipArchiveBuilder
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import com.novamobile.app.keys.ApiKeyParser
import com.novamobile.app.keys.ApiProvider
import com.novamobile.app.visual.ScreenExplainDetector
import com.novamobile.app.visual.VisualExplainerDetector
import com.novamobile.app.voice.SarvamBulbulClient
import com.novamobile.app.voice.SherpaTtsEngine
import com.novamobile.app.voice.SherpaVoicePackOption
import com.novamobile.app.voice.WakeWordMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class NovaCoreUnitTest {
    @Test
    fun wakeWord_acceptsWakeUpAndUthJaoInEnglishAndHindi() {
        assertTrue(WakeWordMatcher.matchStrict("Wake Up").triggered)
        assertTrue(WakeWordMatcher.matchStrict("wakeup").triggered)
        assertTrue(WakeWordMatcher.matchStrict("Uth Jao").triggered)
        assertTrue(WakeWordMatcher.matchStrict("उठ जाओ").triggered)
        assertTrue(WakeWordMatcher.matchStrict("उठो").triggered)
        assertTrue(WakeWordMatcher.matchStrict("वेक अप").triggered)

        val inlineEn = WakeWordMatcher.matchStrict("Wake up turn on flashlight")
        assertTrue(inlineEn.triggered)
        assertEquals("turn on flashlight", inlineEn.trailingCommand)

        val inlineHi = WakeWordMatcher.matchStrict("Uth jao open YouTube")
        assertTrue(inlineHi.triggered)
        assertEquals("open youtube", inlineHi.trailingCommand)

        assertFalse(WakeWordMatcher.matchStrict("Hey Nova").triggered)
        assertFalse(WakeWordMatcher.matchStrict("OpenNova").triggered)
    }

    @Test
    fun apiKeyParser_autoClassifiesMessyAndBackupFormats() {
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

        val backupTxt = """
            #1 Primary Key
            Provider: GEMINI
            Active: Yes
            API Key: AQ.Ab8RN6KTat1XC4EnMxnqSWpZjWVfTshw
            ---
            #2 Backup Key
            Provider: CLOUDFLARE
            Cloudflare Account ID: 11e7902db11df93759f7f771f68c692f
            Active: Yes
            API Key: cfut_4RuaGBrQ7hye0CWeuuMpxmwvviGgQV3aSZBkrhDM
            ---
            #3 Placeholder
            Provider: OPENROUTER
            Active: Yes
            API Key: sk-or-aapki-nayi-key
        """.trimIndent()
        val parsedBackup = ApiKeyParser.parse(backupTxt)
        assertEquals(1, parsedBackup.keysByProvider[ApiProvider.GEMINI]?.size)
        assertEquals(1, parsedBackup.keysByProvider[ApiProvider.CLOUDFLARE]?.size)
        assertEquals(null, parsedBackup.keysByProvider[ApiProvider.OPENROUTER])
        assertEquals("11e7902db11df93759f7f771f68c692f", parsedBackup.cloudflareAccountId)
    }

    @Test
    fun repetitionLoopBreaker_stopsRunawayLoops() {
        val breaker = RepetitionLoopBreaker()
        assertFalse(breaker.appendAndCheck("Photosynthesis converts light into energy. ").shouldStop)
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
        for (b in bytes) out.append(decoder.decodeChunk(byteArrayOf(b), 1))
        out.append(decoder.flush())
        assertEquals(original, out.toString())
    }

    @Test
    fun screenAndVisualDetectors_workCleanly() {
        assertTrue(ScreenExplainDetector.isScreenQuery("tell me what is this"))
        assertTrue(ScreenExplainDetector.isScreenQuery("ye kya hai"))
        assertFalse(ScreenExplainDetector.isScreenQuery("explain how a jet engine works"))
        assertTrue(VisualExplainerDetector.shouldFetchVisuals("Explain how a jet engine works"))
        assertEquals("jet engine", VisualExplainerDetector.extractTopic("Explain how a jet engine works"))
    }

    @Test
    fun historyMemoryRecall_findsRelevantOlderMessages() {
        val older = listOf(
            ChatMessage(id = 1, role = "user", content = "My Arduino drone uses an MPU6050 sensor", timestamp = 100L),
            ChatMessage(id = 2, role = "user", content = "What is the capital of France?", timestamp = 200L),
            ChatMessage(id = 3, role = "assistant", content = "Your Arduino drone PID loop can read MPU6050 gyro values.", timestamp = 300L),
            ChatMessage(id = 4, role = "user", content = "Tell me a joke", timestamp = 400L)
        )
        val recalled = HistoryMemoryRecall.rankRelevantMessages(
            query = "How do I calibrate the MPU6050 on my drone?",
            allOlderMessages = older,
            excludeIds = setOf(4L),
            limit = 2
        )
        assertEquals(2, recalled.size)
        assertEquals(1L, recalled[0].id)
        assertEquals(3L, recalled[1].id)
    }

    @Test
    fun generatedFileParser_extractsCodeFilesAndSanitizesNames() {
        val reply = "Here is your script:\n```python:calc.py\nprint(2 + 2)\n```"
        val files = GeneratedFileParser.extractFiles(reply, "give me calc.py")
        assertEquals(1, files.size)
        assertEquals("calc.py", files[0].fileName)
        assertTrue(files[0].content.contains("print(2 + 2)"))

        val replyNoLabel = "```python\ndef add(a, b):\n    return a + b\n```"
        val inferred = GeneratedFileParser.extractFiles(replyNoLabel, "create math_utils.py")
        assertEquals(1, inferred.size)
        assertEquals("math_utils.py", inferred[0].fileName)

        val unclosedLocal = "Here is code:\n```python\nprint(1 + 1)"
        val recovered = GeneratedFileParser.extractFiles(unclosedLocal, "generate calculator.py")
        assertEquals(1, recovered.size)
        assertEquals("calculator.py", recovered[0].fileName)
        assertTrue(recovered[0].content.contains("print(1 + 1)"))

        val plainTxt = GeneratedFileParser.extractFiles("Hello world notes", "save notes.txt file")
        assertEquals(1, plainTxt.size)
        assertEquals("notes.txt", plainTxt[0].fileName)

        assertEquals("evil.py", GeneratedFileParser.sanitizeFileName("../../evil.py"))
        assertTrue(GeneratedFileParser.isChatExportCommand("export chat"))
        assertTrue(GeneratedFileParser.wantsFileGeneration("create a notes.txt file"))

        val exported = GeneratedFileParser.formatChatExport(
            listOf(ChatMessage(id = 1, role = "user", content = "नमस्ते 🚀", timestamp = 1000L))
        )
        assertTrue(exported.contains("नमस्ते 🚀"))
        assertTrue(exported.contains("USER"))
        assertTrue(GeneratedFileParser.wantsPdfGeneration("generate a pdf on drone with pictures"))
        assertFalse(GeneratedFileParser.wantsPdfGeneration("explain this pdf"))
        assertTrue(LocalAiModelOption.values().size >= 4)
        assertTrue(VoskModelOption.values().size >= 6)
        assertTrue(GeneratedFileParser.wantsZipGeneration("generate one zip.zip file having HTML, CSS for a web page"))
        assertEquals("zip.zip", GeneratedFileParser.extractRequestedFilename("generate one zip.zip file having HTML, CSS"))
        assertEquals("solar system", VisualExplainerDetector.extractTopic("generate a pdf on solar system with pictures and table"))

        val webReply = "Here is your page:\n```html:index.html\n<h1>Hello</h1>\n```\n```css:style.css\nbody { color: cyan; }\n```"
        val webFiles = GeneratedFileParser.extractFiles(webReply, "generate zip.zip having HTML, CSS", forceSaveAsFile = true, maxFiles = 12)
        assertEquals(2, webFiles.size)
        assertEquals("index.html", webFiles[0].fileName)
        assertEquals("style.css", webFiles[1].fileName)

        val zipBytes = ZipArchiveBuilder.createZipBytes(webFiles)
        val entryNames = mutableListOf<String>()
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var e = zis.nextEntry
            while (e != null) {
                entryNames.add(e.name)
                zis.closeEntry()
                e = zis.nextEntry
            }
        }
        assertTrue(entryNames.contains("index.html"))
        assertTrue(entryNames.contains("style.css"))
    }

    @Test
    fun v2VoiceAgentAndEmailDetectors_workAccurately() {
        assertTrue(MultiStepAgentDetector.isReadScreenQuery("read my screen"))
        assertTrue(MultiStepAgentDetector.isReadScreenQuery("screen padho"))
        assertFalse(MultiStepAgentDetector.isReadScreenQuery("read my notes"))

        assertTrue(MultiStepAgentDetector.isEmailCommand("write an email to boss@company.com and send it"))
        assertEquals("boss@company.com", MultiStepAgentDetector.extractEmailAddress("send email to boss@company.com about leave"))
        assertFalse(MultiStepAgentDetector.isEmailCommand("what is email"))

        assertTrue(MultiStepAgentDetector.isMultiStepPhoneTask("open YouTube, search for latest song, and play that"))
        assertTrue(MultiStepAgentDetector.isMultiStepPhoneTask("send WhatsApp message to Rahul saying hello"))
        assertTrue(MultiStepAgentDetector.isMultiStepPhoneTask("message Priya on Instagram saying hi"))
        assertTrue(MultiStepAgentDetector.isMultiStepPhoneTask("open Snapchat and message Aman"))
        assertFalse(MultiStepAgentDetector.isMultiStepPhoneTask("generate calculator.py"))
        assertFalse(MultiStepAgentDetector.isMultiStepPhoneTask("generate zip.zip with html and css"))

        assertTrue(MultiStepAgentDetector.isConfirmReply("yes"))
        assertTrue(MultiStepAgentDetector.isConfirmReply("haan"))
        assertTrue(MultiStepAgentDetector.isCancelReply("cancel"))
        assertTrue(MultiStepAgentDetector.isRiskyLabel("Send message"))
        assertEquals("com.whatsapp", MultiStepAgentDetector.resolveAppPackage("open whatsapp")?.second)

        val parsed = VoiceAgentController.parseAgentAction(
            """{"action":"type","target":4,"text":"latest song","speak":"Typing latest song"}"""
        )
        assertEquals("type", parsed?.action)
        assertEquals(4, parsed?.target)
        assertEquals("latest song", parsed?.text)

        val mime = SmtpEmailSender.buildMimePayload("a@gmail.com", "b@gmail.com", "नमस्ते Subject", "Hello body 🚀")
        assertTrue(mime.contains("=?UTF-8?B?"))
        assertTrue(mime.contains("Content-Transfer-Encoding: base64"))
        assertTrue(mime.endsWith("\r\n.\r\n"))
    }

    @Test
    fun v21SherpaAndSarvamVoiceStack_validatesProperly() {
        assertTrue(SherpaVoicePackOption.values().size >= 5)
        assertEquals(SherpaVoicePackOption.HINDI_ROHAN, SherpaVoicePackOption.fromId("UNKNOWN"))

        val chunks = SherpaTtsEngine.splitIntoSpokenSentences("नमस्ते! आपका Wi-Fi ON हो गया है। Battery is 80 percent.", 40)
        assertTrue(chunks.size >= 2)

        assertEquals("hi-IN", SarvamBulbulClient.detectLanguageCode("आपका timer set हो गया है"))
        assertEquals("en-IN", SarvamBulbulClient.detectLanguageCode("Your timer is set for 5 minutes"))

        // Speaker compatibility guard prevents HTTP 400 mismatches between v4-flash and v3
        assertEquals("shubh_enhi_ads", SarvamBulbulClient.resolveValidSpeaker(SarvamBulbulClient.MODEL_V4_FLASH, "shubh"))
        assertEquals("shubh", SarvamBulbulClient.resolveValidSpeaker(SarvamBulbulClient.MODEL_V3, "aparna_hi_customer"))

        val req = SarvamBulbulClient.buildRequestJson(
            text = "नमस्ते! Nova is ready.",
            model = SarvamBulbulClient.MODEL_V4_FLASH,
            speaker = "aparna_hi_customer",
            pace = 1.05,
            pitch = 0.0,
            loudness = 1.0
        )
        assertEquals("bulbul:v4-flash", req.getString("model"))
        assertEquals("hi-IN", req.getString("language_code"))
        assertEquals("aparna_hi_customer", req.getString("speaker"))
        assertEquals("wav", req.getString("output_audio_codec"))
    }

    @Test
    fun v24AssistiveTapUnlockPaymentNotebookAndDownloadsDetectors_workAccurately() {
        assertTrue(MultiStepAgentDetector.isUnlockPhoneCommand("unlock my phone"))
        assertTrue(MultiStepAgentDetector.isUnlockPhoneCommand("phone unlock karo"))
        assertTrue(MultiStepAgentDetector.isNumberedScreenQuery("show screen numbers"))
        assertEquals("2", MultiStepAgentDetector.extractDirectTapTarget("tap 2"))
        assertEquals("top right", MultiStepAgentDetector.extractDirectTapTarget("tap top right"))
        assertEquals("grid 5", MultiStepAgentDetector.extractDirectTapTarget("tap grid 5"))
        assertEquals("Send", MultiStepAgentDetector.extractDirectTapTarget("click button Send"))

        val centerGrid = com.novamobile.app.automation.NovaAccessibilityService.resolveRegionOrGridPercent("grid 5")
        assertEquals(0.5f, centerGrid?.first ?: -1f, 0.01f)
        assertEquals(0.5f, centerGrid?.second ?: -1f, 0.01f)

        assertTrue(MultiStepAgentDetector.isPaymentOrSensitiveIntent("Pay 500 rupees on PhonePe"))
        assertTrue(MultiStepAgentDetector.isRiskyLabel("Proceed to Pay"))
        assertTrue(MultiStepAgentDetector.isConfirmReply("Yes, proceed"))

        assertTrue(MultiStepAgentDetector.isGeminiNotebookCommand("ask gemini explain quantum tunneling"))
        assertEquals("explain quantum tunneling", MultiStepAgentDetector.extractGeminiNotebookPrompt("ask gemini explain quantum tunneling"))
        assertTrue(MultiStepAgentDetector.isOpenDownloadedPdfCommand("open latest downloaded pdf"))
    }

    @Test
    fun v25MediaPlayCommandAndAutoPlay_workAccurately() {
        val rosemary = com.novamobile.app.automation.PhoneAutomationEngine.parseMediaPlayCommand(
            "play me something about Rosemary in structures"
        )
        assertEquals("Rosemary in structures", rosemary?.query)
        assertEquals(com.novamobile.app.automation.MediaTarget.YOUTUBE, rosemary?.target)
        assertEquals(
            com.novamobile.app.automation.PhoneAutomationEngine.MEDIA_FOCUS_ANY,
            rosemary?.mediaFocus
        )

        val videoReq = com.novamobile.app.automation.PhoneAutomationEngine.parseMediaPlayCommand(
            "play a video about Arduino PID"
        )
        assertEquals("Arduino PID", videoReq?.query)
        assertEquals(com.novamobile.app.automation.MediaTarget.YOUTUBE, videoReq?.target)

        val podcastReq = com.novamobile.app.automation.PhoneAutomationEngine.parseMediaPlayCommand(
            "play a podcast about artificial intelligence"
        )
        assertEquals("podcast about artificial intelligence", podcastReq?.query)
        assertEquals(com.novamobile.app.automation.MediaTarget.AUDIO, podcastReq?.target)
        assertEquals(
            com.novamobile.app.automation.PhoneAutomationEngine.MEDIA_FOCUS_AUDIO,
            podcastReq?.mediaFocus
        )

        val songReq = com.novamobile.app.automation.PhoneAutomationEngine.parseMediaPlayCommand(
            "play music for studying"
        )
        assertEquals("music for studying", songReq?.query)
        assertEquals(com.novamobile.app.automation.MediaTarget.AUDIO, songReq?.target)

        val chalaoLead = com.novamobile.app.automation.PhoneAutomationEngine.parseMediaPlayCommand(
            "chalao Arijit Singh ka gaana"
        )
        assertEquals("Arijit Singh ka gaana", chalaoLead?.query)
        assertEquals(com.novamobile.app.automation.MediaTarget.AUDIO, chalaoLead?.target)

        val chalaoSplit = com.novamobile.app.automation.PhoneAutomationEngine.parseMediaPlayCommand(
            "gaana chalao Tum Hi Ho"
        )
        assertEquals("Tum Hi Ho", chalaoSplit?.query)
        assertEquals(com.novamobile.app.automation.MediaTarget.AUDIO, chalaoSplit?.target)

        val chalaoTrail = com.novamobile.app.automation.PhoneAutomationEngine.parseMediaPlayCommand(
            "black hole documentary chalao"
        )
        assertEquals("black hole documentary", chalaoTrail?.query)
        assertEquals(com.novamobile.app.automation.MediaTarget.YOUTUBE, chalaoTrail?.target)

        // Title containing "and" should still be allowed when not chaining another action
        val tomJerry = com.novamobile.app.automation.PhoneAutomationEngine.parseMediaPlayCommand(
            "play Tom and Jerry"
        )
        assertEquals("Tom and Jerry", tomJerry?.query)

        // Exclusions: multi-step chained commands, named apps, games, device toggles, non-media idioms
        assertEquals(
            null,
            com.novamobile.app.automation.PhoneAutomationEngine.parseMediaPlayCommand(
                "open YouTube, search for latest song, and play that"
            )
        )
        assertEquals(
            null,
            com.novamobile.app.automation.PhoneAutomationEngine.parseMediaPlayCommand(
                "play music and turn volume up"
            )
        )
        assertEquals(
            null,
            com.novamobile.app.automation.PhoneAutomationEngine.parseMediaPlayCommand(
                "play Kesariya on Spotify"
            )
        )
        assertEquals(
            null,
            com.novamobile.app.automation.PhoneAutomationEngine.parseMediaPlayCommand("play chess")
        )
        assertEquals(
            null,
            com.novamobile.app.automation.PhoneAutomationEngine.parseMediaPlayCommand("play a game of ludo")
        )
        assertEquals(
            null,
            com.novamobile.app.automation.PhoneAutomationEngine.parseMediaPlayCommand("play bgmi")
        )
        assertEquals(
            null,
            com.novamobile.app.automation.PhoneAutomationEngine.parseMediaPlayCommand("torch chalao")
        )
        assertEquals(
            null,
            com.novamobile.app.automation.PhoneAutomationEngine.parseMediaPlayCommand("play store")
        )
        assertEquals(
            null,
            com.novamobile.app.automation.PhoneAutomationEngine.parseMediaPlayCommand("play with me")
        )
        assertEquals(
            null,
            com.novamobile.app.automation.PhoneAutomationEngine.parseMediaPlayCommand("play")
        )
        assertEquals(
            null,
            com.novamobile.app.automation.PhoneAutomationEngine.parseMediaPlayCommand("play me")
        )

        // Accessibility auto-play target selection & active-playback detection
        val screenH = 2400
        val searchNodes = listOf(
            com.novamobile.app.automation.UiNodeSummary(1, "Search YouTube", "EditText", "search_edit_text", true, true, false, 40, 80, 900, 180),
            com.novamobile.app.automation.UiNodeSummary(2, "Filters", "Button", "filter_chip", true, false, false, 40, 220, 220, 300),
            com.novamobile.app.automation.UiNodeSummary(3, "Sponsored Buy Now", "ViewGroup", "ad_container", true, false, false, 0, 350, 1080, 620),
            com.novamobile.app.automation.UiNodeSummary(4, "Rosemary in Structures Explained - Engineering Talk", "ViewGroup", "video_result_card", true, false, false, 0, 650, 1080, 1180),
            com.novamobile.app.automation.UiNodeSummary(5, "Home", "Button", "pivot_bar", true, false, false, 0, 2220, 220, 2380)
        )
        assertFalse(
            com.novamobile.app.automation.NovaAccessibilityService.isMediaPlaybackAlreadyActive(
                searchNodes,
                com.novamobile.app.automation.PhoneAutomationEngine.PKG_YOUTUBE,
                screenH
            )
        )
        val picked = com.novamobile.app.automation.NovaAccessibilityService.selectTopPlayableMediaNode(
            searchNodes,
            "Rosemary in structures",
            com.novamobile.app.automation.PhoneAutomationEngine.PKG_YOUTUBE,
            screenH
        )
        assertEquals(4, picked?.id)

        val playingNodes = listOf(
            com.novamobile.app.automation.UiNodeSummary(1, "Pause video", "ImageView", "player_control_play_pause", true, false, false, 450, 320, 630, 500)
        )
        assertTrue(
            com.novamobile.app.automation.NovaAccessibilityService.isMediaPlaybackAlreadyActive(
                playingNodes,
                com.novamobile.app.automation.PhoneAutomationEngine.PKG_YOUTUBE,
                screenH
            )
        )

        // Bottom mini-player Pause should NOT block tapping a fresh search result
        val miniPlayerNodes = listOf(
            com.novamobile.app.automation.UiNodeSummary(1, "Pause", "ImageView", "miniplayer_pause", true, false, false, 900, 2050, 1020, 2170)
        )
        assertFalse(
            com.novamobile.app.automation.NovaAccessibilityService.isMediaPlaybackAlreadyActive(
                miniPlayerNodes,
                com.novamobile.app.automation.PhoneAutomationEngine.PKG_SPOTIFY,
                screenH
            )
        )
    }
}
