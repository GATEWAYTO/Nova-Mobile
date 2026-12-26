package com.novamobile.app.ai

import android.content.Context
import com.novamobile.app.automation.GeminiNotebookHelper
import com.novamobile.app.automation.GuidedUnlockHelper
import com.novamobile.app.automation.MultiStepAgentDetector
import com.novamobile.app.automation.NovaAccessibilityService
import com.novamobile.app.automation.PhoneAutomationEngine
import com.novamobile.app.automation.VoiceAgentController
import com.novamobile.app.files.DownloadsPdfHelper
import com.novamobile.app.data.ChatMessage
import com.novamobile.app.data.HistoryMemoryRecall
import com.novamobile.app.data.NovaDatabaseHelper
import com.novamobile.app.data.PrefsManager
import com.novamobile.app.files.AttachedDocument
import com.novamobile.app.files.FileStorageManager
import com.novamobile.app.files.GeneratedFile
import com.novamobile.app.files.GeneratedFileParser
import com.novamobile.app.files.PdfDocumentGenerator
import com.novamobile.app.files.ZipArchiveBuilder
import com.novamobile.app.keys.ApiKeyStore
import com.novamobile.app.visual.ScreenExplainDetector
import com.novamobile.app.visual.VisualExplainerDetector
import com.novamobile.app.visual.VisualPhoto
import com.novamobile.app.visual.WebPhotoFetcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

class AiOrchestrator(
    private val context: Context,
    private val dbHelper: NovaDatabaseHelper,
    val localEngine: LocalLlamaEngine,
    val cloudClient: CloudAiClient,
    private val keyStore: ApiKeyStore,
    private val automationEngine: PhoneAutomationEngine,
    private val photoFetcher: WebPhotoFetcher,
    private val fileStorage: FileStorageManager,
    private val pdfGenerator: PdfDocumentGenerator,
    private val voiceAgent: VoiceAgentController
) {
    private val prefs = PrefsManager(context)

    suspend fun handleUserQuery(
        userQuery: String,
        history: List<ChatMessage>,
        attachedDoc: AttachedDocument? = null,
        onBeforeScreenshot: (() -> Unit)? = null,
        onStatusUpdate: ((String) -> Unit)? = null,
        onPartialUpdate: (String) -> Unit
    ): AiResponse = coroutineScope {
        // 0. Pending voice/text confirmation for risky actions (Send Email / WhatsApp / Tap Send)
        if (attachedDoc == null && voiceAgent.hasPendingConfirmation()) {
            val confirmRes = voiceAgent.handleConfirmationReply(userQuery, onStatusUpdate)
            if (confirmRes != null) return@coroutineScope confirmRes
        }

        // 0a. Quick command to export full chat history as a .txt file
        if (attachedDoc == null && GeneratedFileParser.isChatExportCommand(userQuery)) {
            val saved = withContext(Dispatchers.IO) {
                val allMsgs = dbHelper.getAllMessagesForExport()
                val text = GeneratedFileParser.formatChatExport(allMsgs)
                fileStorage.saveGeneratedFile(fileStorage.createTimestampedExportName(), text)
            }
            return@coroutineScope AiResponse(
                text = "Exported your full chat history (${saved.readableSize()}) to ${saved.displayLocation}/${saved.name}.",
                providerLabel = "Chat Export",
                files = listOf(saved)
            )
        }

        // 0b. Circle-to-Search style screen analysis (only when no document is attached)
        if (attachedDoc == null && ScreenExplainDetector.isScreenQuery(userQuery)) {
            return@coroutineScope captureAndExplainScreen(userQuery, onBeforeScreenshot, onStatusUpdate)
        }

        // 0c. Voice Unlock Flow ("Unlock phone" after "Wake up")
        if (attachedDoc == null && MultiStepAgentDetector.isUnlockPhoneCommand(userQuery)) {
            onStatusUpdate?.invoke("Waking screen & unlocking...")
            val unlockMsg = GuidedUnlockHelper.executeVoiceUnlock(
                context = context,
                encryptedPin = keyStore.unlockPin,
                service = NovaAccessibilityService.instance
            )
            return@coroutineScope AiResponse(text = unlockMsg, providerLabel = "Unlock Assistant")
        }

        // 0d. Downloads PDF Pickup ("open downloaded pdf", "read latest downloaded pdf")
        if (attachedDoc == null && MultiStepAgentDetector.isOpenDownloadedPdfCommand(userQuery)) {
            val latest = withContext(Dispatchers.IO) { DownloadsPdfHelper.findLatestDownloadedPdf(context) }
                ?: return@coroutineScope AiResponse(
                    text = "No PDF file found in your Downloads folder yet.",
                    providerLabel = "Downloads PDF"
                )
            val opened = DownloadsPdfHelper.openPdfInViewer(context, latest)
            val msg = if (opened) {
                "Opened your latest downloaded PDF: ${latest.name}."
            } else {
                "Found ${latest.name} in Downloads, but no PDF viewer app could open it."
            }
            return@coroutineScope AiResponse(text = msg, providerLabel = "Downloads PDF")
        }

        // 0e. Dedicated Gemini Notebook ("Nova Mobile") Handoff
        if (attachedDoc == null && MultiStepAgentDetector.isGeminiNotebookCommand(userQuery)) {
            onBeforeScreenshot?.invoke()
            val promptForGemini = MultiStepAgentDetector.extractGeminiNotebookPrompt(userQuery)
            val resMsg = GeminiNotebookHelper.askInDedicatedGeminiNotebook(context, promptForGemini, onStatusUpdate)
            return@coroutineScope AiResponse(text = resMsg, providerLabel = "Gemini Notebook")
        }

        // 1. Offline Screen Reader & Numbered Screen Elements for blind & hands-free users
        if (attachedDoc == null && MultiStepAgentDetector.isNumberedScreenQuery(userQuery)) {
            val service = NovaAccessibilityService.instance
            if (service != null) {
                onBeforeScreenshot?.invoke()
                delay(180L)
                return@coroutineScope AiResponse(
                    text = service.readNumberedScreenElements(),
                    providerLabel = "Assistive Screen Numbers"
                )
            }
            return@coroutineScope AiResponse(
                text = "Turn on 'Nova Assistive Hands-Free' in Android Settings → Accessibility first.",
                providerLabel = "Accessibility Needed",
                isCorrupted = true
            )
        }

        if (attachedDoc == null && MultiStepAgentDetector.isReadScreenQuery(userQuery)) {
            val service = NovaAccessibilityService.instance
            if (service != null) {
                onBeforeScreenshot?.invoke()
                delay(180L)
                val screenText = if (prefs.blindAccessibleMode) service.readNumberedScreenElements() else service.readScreenText()
                return@coroutineScope AiResponse(text = screenText, providerLabel = "Screen Reader (Offline)")
            }
            return@coroutineScope AiResponse(
                text = "Turn on 'Nova Assistive Hands-Free' in Android Settings → Accessibility so Nova can read your screen aloud offline.",
                providerLabel = "Accessibility Needed",
                isCorrupted = true
            )
        }

        // 1-pre. Universal Direct Tap Anywhere ("tap 2", "tap top right", "tap grid 5", "tap Send")
        val directTap = if (attachedDoc == null) MultiStepAgentDetector.extractDirectTapTarget(userQuery) else null
        if (directTap != null) {
            val service = NovaAccessibilityService.instance
                ?: return@coroutineScope AiResponse(
                    text = "Turn on 'Nova Assistive Hands-Free' in Android Settings → Accessibility to tap by voice.",
                    providerLabel = "Accessibility Needed",
                    isCorrupted = true
                )
            onBeforeScreenshot?.invoke()
            delay(160L)
            val num = directTap.toIntOrNull()
            if (num != null) {
                val target = service.getLastNodeById(num)
                if (prefs.confirmSensitiveActions && target != null && MultiStepAgentDetector.isRiskyLabel(target.label)) {
                    return@coroutineScope AiResponse(
                        text = "Item $num is \"${target.label}\", which looks like a sensitive action. Say \"Tap ${target.label}\" only if you want to confirm.",
                        providerLabel = "Safety Gate"
                    )
                }
                val ok = service.clickNodeById(num)
                val label = target?.label ?: "item $num"
                return@coroutineScope AiResponse(
                    text = if (ok) "Tapped $num: $label." else "Could not find item $num on screen. Say \"Screen numbers\" first.",
                    providerLabel = "Assistive Tap"
                )
            }
            val pct = NovaAccessibilityService.resolveRegionOrGridPercent(directTap)
            if (pct != null) {
                val ok = service.tapNormalized(pct.first, pct.second)
                return@coroutineScope AiResponse(
                    text = if (ok) "Tapped $directTap." else "Could not dispatch gesture tap on $directTap.",
                    providerLabel = "Assistive Grid Tap"
                )
            }
            if (prefs.confirmSensitiveActions && MultiStepAgentDetector.isRiskyLabel(directTap)) {
                return@coroutineScope voiceAgent.runMultiStepGoal("Tap $directTap", onStatusUpdate)
            }
            val tapped = service.clickNodeByLabel(directTap)
            if (tapped != null) {
                return@coroutineScope AiResponse(text = "Tapped \"${tapped.label}\".", providerLabel = "Assistive Tap")
            }
        }

        // 1a. Offline single-step phone utilities (flashlight, battery, timers, notes, open single app, call)
        if (attachedDoc == null) {
            val autoReply = automationEngine.tryHandleCommand(userQuery)
            if (autoReply != null) {
                return@coroutineScope AiResponse(text = autoReply, providerLabel = "Offline Utility")
            }
        }

        // 1b. Automatic Email drafting + Gmail SMTP send / handoff
        if (attachedDoc == null && MultiStepAgentDetector.isEmailCommand(userQuery)) {
            return@coroutineScope voiceAgent.handleEmailRequest(userQuery, onStatusUpdate)
        }

        // 1c. Multi-step Phone Control Agent (YouTube, WhatsApp, Instagram, Snapchat, etc.)
        // Automatically overrides Local AI (LOC) mode to use Cloud API key when enabled!
        if (attachedDoc == null && prefs.autoCloudAgentOverride && MultiStepAgentDetector.isMultiStepPhoneTask(userQuery)) {
            onBeforeScreenshot?.invoke()
            onStatusUpdate?.invoke("Multi-step task → Cloud AI Agent Override...")
            return@coroutineScope voiceAgent.runMultiStepGoal(userQuery, onStatusUpdate)
        }

        val wantsPdf = GeneratedFileParser.wantsPdfGeneration(userQuery)
        val wantsZip = !wantsPdf && GeneratedFileParser.wantsZipGeneration(userQuery)

        // 1a. Pasted or uploaded image handling (Vision AI + optional PDF embedding)
        if (attachedDoc != null && attachedDoc.isImage && attachedDoc.base64Jpeg != null) {
            onStatusUpdate?.invoke("Analyzing picture...")
            val visionRes = cloudClient.analyzeScreenImage(
                base64Jpeg = attachedDoc.base64Jpeg,
                userQuestion = userQuery,
                maxTokens = if (wantsPdf) 1024 else 420
            )
            val baseAi = visionRes.getOrElse { err ->
                AiResponse(
                    text = if (wantsPdf) "Attached image: ${attachedDoc.fileName}.\n$userQuery" else "Could not analyze picture: ${err.message}",
                    providerLabel = "Image Fallback",
                    isCorrupted = !wantsPdf
                )
            }
            if (wantsPdf && !baseAi.isCorrupted) {
                onStatusUpdate?.invoke("Building PDF with picture...")
                val localImgs = listOfNotNull(attachedDoc.localImagePath)
                val fallbackWebPhotos = if (localImgs.isEmpty()) {
                    val topic = VisualExplainerDetector.extractTopic(userQuery)
                    if (topic.isNotBlank()) photoFetcher.fetchPhotosForTopic(topic) else emptyList()
                } else emptyList()
                val pdfTitle = VisualExplainerDetector.extractTopic(userQuery).ifBlank { attachedDoc.fileName }
                val pdfBytes = pdfGenerator.generatePdfBytes(
                    title = pdfTitle.replaceFirstChar { it.uppercase() },
                    bodyText = baseAi.text,
                    localImagePaths = localImgs,
                    webPhotos = fallbackWebPhotos
                )
                if (pdfBytes.isSuccess) {
                    val fileName = GeneratedFileParser.extractRequestedFilename(userQuery)
                        ?: "nova_report_${System.currentTimeMillis() % 100000}.pdf"
                    val finalName = if (fileName.endsWith(".pdf", true)) fileName else "${fileName.substringBeforeLast('.')}.pdf"
                    val saved = withContext(Dispatchers.IO) { fileStorage.saveBinaryFile(finalName, pdfBytes.getOrThrow()) }
                    return@coroutineScope baseAi.copy(files = listOf(saved))
                }
            }
            return@coroutineScope attachGeneratedFilesIfAny(baseAi, userQuery)
        }

        // 1b. Scanned/image-only PDF handling via Gemini inlineData (application/pdf)
        if (attachedDoc != null && attachedDoc.isScannedPdf && attachedDoc.base64Pdf != null) {
            onStatusUpdate?.invoke("Reading scanned PDF...")
            val pdfRes = cloudClient.analyzePdfDocument(
                base64Pdf = attachedDoc.base64Pdf,
                fileName = attachedDoc.fileName,
                userQuestion = userQuery,
                maxTokens = if (prefs.quickAnswerMode) 512 else 1280
            )
            val finalRes = pdfRes.getOrElse { err ->
                AiResponse(
                    text = "Could not explain scanned PDF: ${err.message}",
                    providerLabel = "PDF Fallback",
                    isCorrupted = true
                )
            }
            return@coroutineScope attachGeneratedFilesIfAny(finalRes, userQuery)
        }

        val wantsFile = !wantsPdf && !wantsZip && GeneratedFileParser.wantsFileGeneration(userQuery)
        val shouldFetchWebPhotos = prefs.visualModeForced || wantsPdf ||
            (attachedDoc == null && !wantsFile && !wantsZip && VisualExplainerDetector.shouldFetchVisuals(userQuery))

        val visualDeferred = if (shouldFetchWebPhotos) {
            val topic = VisualExplainerDetector.extractTopic(userQuery)
            if (topic.isNotBlank()) async(Dispatchers.IO) { photoFetcher.fetchPhotosForTopic(topic) } else null
        } else null

        // Continuous recent history + keyword-matched memory recall across entire SQLite chat log
        val effectiveHistory = if (history.isNotEmpty()) history else dbHelper.getRecentMessages(12)
        val recentWindowIds = effectiveHistory.takeLast(10).map { it.id }.toSet()
        val recalledMemories = if (attachedDoc == null) {
            dbHelper.searchRelevantHistory(userQuery, recentWindowIds, limit = 4)
        } else emptyList()
        val memoryBlock = HistoryMemoryRecall.formatMemoryBlock(recalledMemories, maxCharsPerMsg = 160)

        val fileInstruction = when {
            wantsZip -> "\n\nZIP PROJECT GENERATION: The user wants a downloadable .zip archive containing multiple files (such as index.html, style.css, script.js). Output EACH file in its own fenced code block with the exact filename in the header (for example:\n```html:index.html\n...\n```\n```css:style.css\n...\n```). Include complete, working code for every file."
            wantsPdf -> "\n\nPDF DOCUMENT FORMAT: Write a well-structured report with clear headings (## Section), concise bullet points, and standard Markdown tables (| Column 1 | Column 2 |) for any comparisons, specs, or schedules. Do not write placeholder text like 'Picture 2'."
            wantsFile -> {
                val reqName = GeneratedFileParser.extractRequestedFilename(userQuery)
                val hint = if (reqName != null) "Use ```lang:$reqName as the fenced code block header." else "Wrap the complete file contents in a fenced code block with filename (e.g. ```python:script.py or ```txt:notes.txt)."
                "\n\nFILE GENERATION: The user wants a downloadable file. $hint Include the complete runnable content without omitting parts."
            }
            else -> ""
        }

        val systemPrompt = buildSystemPrompt(prefs.quickAnswerMode && attachedDoc == null && !wantsFile && !wantsPdf && !wantsZip) +
            memoryBlock + fileInstruction

        // Build effective query including uploaded TXT/PY/PDF extracted content safely sized per backend
        val cloudUserMsg = if (attachedDoc != null) buildDocPrompt(attachedDoc, userQuery, 15_000) else userQuery
        val localCharCap = if (prefs.extendedContext2048) 5_000 else 2_200
        val localUserMsg = if (attachedDoc != null) buildDocPrompt(attachedDoc, userQuery, localCharCap) else userQuery

        val cloudMaxTokens = when {
            wantsZip -> 2048
            wantsFile -> 1536
            wantsPdf -> 1400
            attachedDoc != null -> 900
            prefs.quickAnswerMode -> 256
            else -> 512
        }
        val localMaxTokens = when {
            wantsZip -> 768
            wantsFile -> 512
            wantsPdf -> 512
            attachedDoc != null -> 384
            prefs.quickAnswerMode -> 256
            else -> 512
        }

        val aiRes = if (prefs.cloudFirst && keyStore.hasAnyCloudKey()) {
            val cloud = cloudClient.generateWithFailover(systemPrompt, effectiveHistory, cloudUserMsg, cloudMaxTokens)
            if (cloud.isSuccess) cloud.getOrThrow()
            else localEngine.generate(systemPrompt, effectiveHistory, localUserMsg, localMaxTokens, onPartialUpdate).getOrElse {
                AiResponse(text = buildOfflineHint(it.message), providerLabel = "Fallback", isCorrupted = true)
            }
        } else {
            val local = localEngine.generate(systemPrompt, effectiveHistory, localUserMsg, localMaxTokens, onPartialUpdate)
            if (local.isSuccess) local.getOrThrow()
            else if (keyStore.hasAnyCloudKey()) {
                cloudClient.generateWithFailover(systemPrompt, effectiveHistory, cloudUserMsg, cloudMaxTokens).getOrElse {
                    AiResponse(text = buildOfflineHint(it.message), providerLabel = "Fallback", isCorrupted = true)
                }
            } else {
                AiResponse(text = buildOfflineHint(local.exceptionOrNull()?.message), providerLabel = "Setup Needed", isCorrupted = true)
            }
        }

        val photos: List<VisualPhoto> = try { visualDeferred?.await() ?: emptyList() } catch (_: Exception) { emptyList() }
        if (wantsPdf && !aiRes.isCorrupted && aiRes.text.isNotBlank()) {
            onStatusUpdate?.invoke("Generating PDF...")
            val pdfTitle = VisualExplainerDetector.extractTopic(userQuery).ifBlank { userQuery.take(48) }
            val pdfBytes = pdfGenerator.generatePdfBytes(
                title = pdfTitle.replaceFirstChar { it.uppercase() },
                bodyText = aiRes.text,
                localImagePaths = listOfNotNull(attachedDoc?.localImagePath),
                webPhotos = photos
            )
            if (pdfBytes.isSuccess) {
                val rawName = GeneratedFileParser.extractRequestedFilename(userQuery)
                    ?: "nova_${pdfTitle.replace(Regex("[^A-Za-z0-9]+"), "_").take(28).trim('_')}.pdf"
                val finalName = if (rawName.endsWith(".pdf", true)) rawName else "${rawName.substringBeforeLast('.')}.pdf"
                val savedPdf = withContext(Dispatchers.IO) { fileStorage.saveBinaryFile(finalName, pdfBytes.getOrThrow()) }
                return@coroutineScope aiRes.copy(photos = photos, files = listOf(savedPdf))
            }
        }
        if (wantsZip && !aiRes.isCorrupted && aiRes.text.isNotBlank()) {
            onStatusUpdate?.invoke("Packaging ZIP archive...")
            val extracted = GeneratedFileParser.extractFiles(
                aiText = aiRes.text,
                userQuery = userQuery,
                forceSaveAsFile = true,
                maxFiles = 12
            )
            if (extracted.isNotEmpty()) {
                val rawZipName = GeneratedFileParser.extractRequestedFilename(userQuery)
                    ?.let { if (it.endsWith(".zip", true)) it else "${it.substringBeforeLast('.')}.zip" }
                    ?: "nova_bundle_${System.currentTimeMillis() % 100000}.zip"
                val savedZip = withContext(Dispatchers.IO) {
                    val zipBytes = ZipArchiveBuilder.createZipBytes(extracted)
                    fileStorage.saveBinaryFile(rawZipName, zipBytes)
                }
                return@coroutineScope aiRes.copy(photos = photos, files = listOf(savedZip))
            }
        }
        attachGeneratedFilesIfAny(aiRes.copy(photos = photos), userQuery)
    }

    private suspend fun attachGeneratedFilesIfAny(res: AiResponse, userQuery: String): AiResponse {
        if (res.isCorrupted || res.text.isBlank()) return res
        val pending = GeneratedFileParser.extractFiles(res.text, userQuery, forceSaveAsFile = false)
        if (pending.isEmpty()) return res

        val savedFiles: List<GeneratedFile> = withContext(Dispatchers.IO) {
            pending.map { item -> fileStorage.saveGeneratedFile(item.fileName, item.content) }
        }
        return res.copy(files = savedFiles)
    }

    private fun buildDocPrompt(doc: AttachedDocument, userQuestion: String, charCap: Int): String {
        val body = doc.extractedText.take(charCap)
        val note = if (doc.truncated || doc.extractedText.length > charCap) {
            "\n[Note: Document preview trimmed to $charCap chars to fit memory limits.]"
        } else ""
        return """Uploaded file: ${doc.fileName} (${doc.pageInfo})
--- FILE CONTENT ---
$body
--- END FILE CONTENT ---$note

User request: $userQuestion"""
    }

    private suspend fun captureAndExplainScreen(
        userQuery: String,
        onBeforeScreenshot: (() -> Unit)?,
        onStatusUpdate: ((String) -> Unit)?
    ): AiResponse {
        val service = NovaAccessibilityService.instance
            ?: return AiResponse(
                text = "Turn on 'Nova Hands-Free Automation' in Android Settings → Accessibility so Nova can take a quick screenshot and explain what is on your screen.",
                providerLabel = "Accessibility Needed",
                isCorrupted = true
            )

        onBeforeScreenshot?.invoke()
        delay(220L)

        val base64 = service.captureScreenJpegBase64(maxDim = 960, quality = 72).getOrElse { err ->
            return AiResponse(text = "Could not capture screen: ${err.message}", providerLabel = "Screen Capture", isCorrupted = true)
        }

        onStatusUpdate?.invoke("Analyzing screen...")
        val maxTok = if (prefs.quickAnswerMode) 260 else 512
        return cloudClient.analyzeScreenImage(base64, userQuery, maxTok).getOrElse { err ->
            AiResponse(text = "Screen captured, but vision analysis failed: ${err.message}", providerLabel = "Vision Fallback", isCorrupted = true)
        }
    }

    private fun buildSystemPrompt(quickMode: Boolean): String {
        val scriptRule = " When replying in Hindi or Hinglish, always write Hindi words in Devanagari script (हिंदी) and keep English or technical words in English letters (for example: आपका Wi-Fi ON हो गया है) so voice speech pronounces both naturally."
        val antiHallucinationRule = " STRICT ACTION HONESTY: You are replying with text only right now — NEVER claim, pretend, or imply that you are playing a video, song, podcast, or audio, or that you opened an app, sent a message or email, toggled a setting, or executed any phone action. If a request to play media or perform a device action reaches this text chat, clearly state that you cannot start playback or execute that action from a text reply."
        return if (quickMode) {
            "You are Nova Mobile, a concise personal voice assistant. Reply clearly in 2-4 short sentences in the user's language (English, Hindi, or Hinglish). Never repeat words.$scriptRule$antiHallucinationRule"
        } else {
            "You are Nova Mobile, a helpful hands-free personal AI assistant on Android. Answer clearly and accurately in the user's language (English, Hindi, or Hinglish) with clean formatting.$scriptRule$antiHallucinationRule"
        }
    }

    private fun buildOfflineHint(reason: String?): String =
        "Nova could not reach the local 0.5B model or a cloud AI key.\n" +
            "• Offline: Download Qwen2.5-0.5B in Setup Wizard.\n" +
            "• Cloud: Open Settings → Import API Keys from Text.\n" +
            "• Gemini Fallback: Say \"Ask Gemini <your question>\" to use your dedicated \"${prefs.geminiNotebookName}\" notebook.\n" +
            if (!reason.isNullOrBlank()) "Details: $reason" else ""
}
