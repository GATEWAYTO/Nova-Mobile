package com.novamobile.app.automation

import android.content.Context
import com.novamobile.app.ai.AiResponse
import com.novamobile.app.ai.CloudAiClient
import com.novamobile.app.ai.LocalLlamaEngine
import com.novamobile.app.data.PrefsManager
import com.novamobile.app.keys.ApiKeyStore
import com.novamobile.app.voice.NovaTtsManager
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.util.Locale

data class AgentAction(
    val action: String,
    val target: Int = -1,
    val text: String = "",
    val app: String = "",
    val speak: String = ""
)

sealed class PendingSensitiveAction {
    data class EmailSend(
        val to: String,
        val subject: String,
        val body: String
    ) : PendingSensitiveAction()

    data class AccessibilityClick(
        val targetId: Int,
        val label: String,
        val originalGoal: String
    ) : PendingSensitiveAction()

    data class ApprovedMultiStepGoal(
        val goal: String
    ) : PendingSensitiveAction()
}

/**
 * Hands-free screen-reading & phone-controlling AI Agent for blind & voice-first users.
 * Automatically overrides Local AI mode to use Cloud API keys for multi-step UI tasks
 * (YouTube, WhatsApp, Instagram, Snapchat, Gmail, Chrome, etc.), speaks each step aloud,
 * and pauses for voice confirmation before risky actions (Send, Delete, Pay, Email).
 */
class VoiceAgentController(
    private val context: Context,
    private val cloudClient: CloudAiClient,
    private val localEngine: LocalLlamaEngine,
    private val keyStore: ApiKeyStore,
    private val phoneEngine: PhoneAutomationEngine,
    private val ttsManager: NovaTtsManager
) {
    private val prefs = PrefsManager(context)
    @Volatile private var pendingAction: PendingSensitiveAction? = null

    companion object {
        fun parseAgentAction(rawText: String): AgentAction? {
            val start = rawText.indexOf('{')
            val end = rawText.lastIndexOf('}')
            if (start == -1 || end <= start) return null
            return try {
                val obj = JSONObject(rawText.substring(start, end + 1))
                val action = obj.optString("action").trim().lowercase(Locale.ROOT)
                if (action.isBlank()) return null
                AgentAction(
                    action = action,
                    target = obj.optInt("target", -1),
                    text = obj.optString("text", "").trim(),
                    app = obj.optString("app", "").trim(),
                    speak = obj.optString("speak", "").trim()
                )
            } catch (_: Exception) {
                null
            }
        }
    }

    fun hasPendingConfirmation(): Boolean = pendingAction != null

    suspend fun handleConfirmationReply(
        userQuery: String,
        onStatusUpdate: ((String) -> Unit)? = null
    ): AiResponse? {
        val pending = pendingAction ?: return null

        if (MultiStepAgentDetector.isCancelReply(userQuery)) {
            pendingAction = null
            ttsManager.playErrorTone()
            return AiResponse("Cancelled as requested.", "Voice Agent")
        }

        if (!MultiStepAgentDetector.isConfirmReply(userQuery)) {
            // User asked something unrelated — clear stale pending confirmation and let normal routing proceed
            pendingAction = null
            return null
        }

        pendingAction = null
        return when (pending) {
            is PendingSensitiveAction.EmailSend -> {
                onStatusUpdate?.invoke("Sending email via Gmail SMTP...")
                val res = SmtpEmailSender.sendGmail(
                    fromEmail = keyStore.gmailAddress.orEmpty(),
                    appPassword = keyStore.gmailAppPassword.orEmpty(),
                    toEmail = pending.to,
                    subject = pending.subject,
                    body = pending.body
                )
                if (res.isSuccess) {
                    ttsManager.playSuccessChime()
                    AiResponse(res.getOrThrow(), "Auto-Email (SMTP)")
                } else {
                    ttsManager.playErrorTone()
                    // Fallback to Gmail composer so the user never loses their drafted message
                    phoneEngine.openEmailComposer(pending.to, pending.subject, pending.body)
                    AiResponse(
                        "SMTP send failed (${res.exceptionOrNull()?.message}). Opened Gmail with your email pre-filled instead.",
                        "Email Fallback"
                    )
                }
            }

            is PendingSensitiveAction.AccessibilityClick -> {
                val service = NovaAccessibilityService.instance
                    ?: return AiResponse("Accessibility Service disconnected.", "Voice Agent", isCorrupted = true)
                onStatusUpdate?.invoke("Confirming tap on ${pending.label}...")
                val ok = service.clickNodeById(pending.targetId)
                if (ok) {
                    ttsManager.playSuccessChime()
                    AiResponse("Confirmed and tapped \"${pending.label}\".", "Voice Agent")
                } else {
                    ttsManager.playErrorTone()
                    AiResponse("Could not tap \"${pending.label}\" — the screen may have changed.", "Voice Agent")
                }
            }

            is PendingSensitiveAction.ApprovedMultiStepGoal -> {
                ttsManager.playStepTick()
                runMultiStepGoal(pending.goal, onStatusUpdate, alreadyApproved = true)
            }
        }
    }

    suspend fun handleEmailRequest(
        userQuery: String,
        onStatusUpdate: ((String) -> Unit)? = null
    ): AiResponse {
        val recipient = MultiStepAgentDetector.extractEmailAddress(userQuery)
        if (recipient.isNullOrBlank()) {
            return AiResponse(
                "Please include the recipient's email address (for example: \"Send email to rahul@gmail.com about tomorrow's meeting\").",
                "Email Assistant"
            )
        }

        onStatusUpdate?.invoke("Drafting email...")
        val emailSysPrompt = """You are an email writer. Write a clean, natural email for the user's request.
Reply ONLY in valid JSON with keys "subject" and "body" (no markdown fences):
{"subject":"Short clear subject","body":"Full email body"}"""

        val draftRaw = if (keyStore.hasAnyCloudKey()) {
            cloudClient.generateWithFailover(emailSysPrompt, emptyList(), userQuery, 450)
                .getOrNull()?.text
        } else {
            localEngine.generate(emailSysPrompt, emptyList(), userQuery, 320) {}
                .getOrNull()?.text
        }

        var subject = "Message from Nova Mobile"
        var body = userQuery
        if (!draftRaw.isNullOrBlank()) {
            val sIdx = draftRaw.indexOf('{')
            val eIdx = draftRaw.lastIndexOf('}')
            if (sIdx != -1 && eIdx > sIdx) {
                try {
                    val obj = JSONObject(draftRaw.substring(sIdx, eIdx + 1))
                    subject = obj.optString("subject", subject).ifBlank { subject }
                    body = obj.optString("body", body).ifBlank { body }
                } catch (_: Exception) {
                    body = draftRaw.trim()
                }
            } else {
                body = draftRaw.trim()
            }
        }

        if (keyStore.hasGmailSmtpConfig()) {
            if (prefs.confirmSensitiveActions) {
                pendingAction = PendingSensitiveAction.EmailSend(recipient, subject, body)
                val preview = "Email ready to send automatically via Gmail SMTP:\n" +
                    "To: $recipient\nSubject: $subject\n\n$body\n\nSay \"Yes\" to send now, or \"Cancel\"."
                return AiResponse(preview, "Email Confirmation")
            } else {
                onStatusUpdate?.invoke("Sending email...")
                val res = SmtpEmailSender.sendGmail(
                    keyStore.gmailAddress.orEmpty(),
                    keyStore.gmailAppPassword.orEmpty(),
                    recipient,
                    subject,
                    body
                )
                return if (res.isSuccess) {
                    ttsManager.playSuccessChime()
                    AiResponse("${res.getOrThrow()}\n\nSubject: $subject\n$body", "Auto-Email (SMTP)")
                } else {
                    phoneEngine.openEmailComposer(recipient, subject, body)
                    AiResponse(
                        "SMTP send failed (${res.exceptionOrNull()?.message}). Opened Gmail pre-filled instead.",
                        "Email Fallback"
                    )
                }
            }
        }

        // No Gmail SMTP configured -> open Gmail pre-filled + show drafted email
        phoneEngine.openEmailComposer(recipient, subject, body)
        return AiResponse(
            "Drafted your email and opened your email app pre-filled (configure Gmail SMTP App Password in Settings for silent 100% automatic sending):\n\n" +
                "To: $recipient\nSubject: $subject\n\n$body",
            "Email Draft"
        )
    }

    /**
     * Runs the step-by-step Cloud AI Accessibility Agent loop.
     * Automatically overrides Local AI mode to use Cloud API keys even when prefs.cloudFirst == false.
     */
    suspend fun runMultiStepGoal(
        userGoal: String,
        onStatusUpdate: ((String) -> Unit)? = null,
        alreadyApproved: Boolean = false
    ): AiResponse {
        if (!alreadyApproved && prefs.confirmSensitiveActions && MultiStepAgentDetector.isPaymentOrSensitiveIntent(userGoal)) {
            pendingAction = PendingSensitiveAction.ApprovedMultiStepGoal(userGoal)
            return AiResponse(
                text = "Permission required before executing a payment or financial action:\n\"$userGoal\"\n\nSay \"Yes, proceed\" to approve, or \"Cancel\".",
                providerLabel = "Payment Approval Gate"
            )
        }
        val service = NovaAccessibilityService.instance
            ?: return AiResponse(
                text = "Turn on 'Nova Hands-Free Automation' in Android Settings → Accessibility so Nova can read screens and tap buttons for you.",
                providerLabel = "Accessibility Needed",
                isCorrupted = true
            )

        if (!keyStore.hasAnyCloudKey()) {
            return AiResponse(
                text = "Multi-step phone automation automatically uses Cloud AI for accuracy. Import a Gemini or Groq API key in Settings → Import API Keys.",
                providerLabel = "Cloud Key Needed",
                isCorrupted = true
            )
        }

        val log = mutableListOf<String>()
        val lower = userGoal.lowercase(Locale.ROOT)

        // Fast-path: WhatsApp message with contact lookup + deep link
        if (lower.contains("whatsapp")) {
            val waHandled = tryWhatsAppFastLaunch(userGoal, log, onStatusUpdate)
            if (waHandled) delay(1500L)
        } else {
            // Pre-launch the target app immediately if clearly named (YouTube, Instagram, Snapchat, etc.)
            val appTarget = MultiStepAgentDetector.resolveAppPackage(userGoal)
            if (appTarget != null) {
                val msg = phoneEngine.launchAppByPackageOrName(appTarget.second)
                    ?: phoneEngine.launchAppByPackageOrName(appTarget.first)
                if (msg != null) {
                    log.add(msg)
                    narrateStep(msg, onStatusUpdate)
                    delay(1400L)
                }
            }
        }

        val agentSystemPrompt = """You are Nova Mobile's Android Accessibility Voice Agent.
You control the phone step-by-step for the user (who may be blind).
Return ONLY ONE compact JSON object per step (no extra text, no markdown):
{"action":"open_app|click|type|enter|scroll_down|scroll_up|back|home|confirm_needed|done","target":1,"text":"","app":"","speak":"Short 3-6 word narration"}
Rules:
- Use "click" with "target" (node id) to tap a button/video/chat.
- Use "type" with "target" (INPUT node id) and "text" to type into a search or message box.
- Use "enter" after typing a search query to submit.
- Use "confirm_needed" with "target" BEFORE tapping a final Send/Pay/Delete button if user hasn't confirmed yet.
- Use "done" when the goal is complete (e.g., video playing, chat opened/sent, result reached)."""

        val maxSteps = 8
        for (step in 1..maxSteps) {
            onStatusUpdate?.invoke("Agent Step $step/$maxSteps (Cloud Override)...")
            val nodes = service.dumpInteractiveNodes(maxNodes = 40, maxDepth = 15)
            val pkg = service.getCurrentPackageName()
            val uiDump = if (nodes.isEmpty()) "(no visible interactive nodes)" else nodes.joinToString("\n") { it.toCompactLine() }

            val stepPrompt = """Goal: $userGoal
Step: $step of $maxSteps
Current App Package: $pkg
Previous Steps: ${if (log.isEmpty()) "None" else log.takeLast(4).joinToString(" -> ")}
Visible Screen Elements:
$uiDump
Return the next JSON action:"""

            val cloudRes = cloudClient.generateWithFailover(agentSystemPrompt, emptyList(), stepPrompt, 220)
            if (cloudRes.isFailure) {
                ttsManager.playErrorTone()
                return AiResponse(
                    text = "Voice Agent stopped at step $step: ${cloudRes.exceptionOrNull()?.message}\nCompleted: ${log.joinToString(" → ")}",
                    providerLabel = "Voice Agent",
                    isCorrupted = log.isEmpty()
                )
            }

            val parsed = parseAgentAction(cloudRes.getOrThrow().text)
                ?: return AiResponse(
                    text = "Voice Agent completed steps: ${log.joinToString(" → ").ifBlank { "None" }}.\nLast screen note: ${cloudRes.getOrThrow().text.take(160)}",
                    providerLabel = "Voice Agent (Cloud)"
                )

            if (parsed.speak.isNotBlank()) {
                narrateStep(parsed.speak, onStatusUpdate)
            }

            when (parsed.action) {
                "done" -> {
                    ttsManager.playSuccessChime()
                    val summary = parsed.speak.ifBlank { "Task completed." }
                    log.add(summary)
                    return AiResponse(
                        text = "$summary\n\nSteps: ${log.joinToString(" → ")}",
                        providerLabel = "Voice Agent (Cloud)"
                    )
                }

                "confirm_needed" -> {
                    val targetNode = service.getLastNodeById(parsed.target)
                    val label = targetNode?.label ?: "Send / Confirm"
                    pendingAction = PendingSensitiveAction.AccessibilityClick(parsed.target, label, userGoal)
                    val promptMsg = "Ready to tap \"$label\". Say \"Yes\" to confirm or \"Cancel\"."
                    return AiResponse(promptMsg, "Voice Agent Confirm")
                }

                "open_app" -> {
                    val appName = parsed.app.ifBlank { parsed.text }
                    val resMsg = phoneEngine.launchAppByPackageOrName(appName) ?: "Could not find app $appName."
                    log.add(resMsg)
                }

                "click" -> {
                    val targetNode = service.getLastNodeById(parsed.target)
                    val label = targetNode?.label ?: "item #${parsed.target}"
                    if (prefs.confirmSensitiveActions && targetNode != null && MultiStepAgentDetector.isRiskyLabel(label)) {
                        pendingAction = PendingSensitiveAction.AccessibilityClick(parsed.target, label, userGoal)
                        return AiResponse(
                            "Ready to tap \"$label\" to finish \"$userGoal\". Say \"Yes\" to confirm or \"Cancel\".",
                            "Voice Agent Confirm"
                        )
                    }
                    val ok = service.clickNodeById(parsed.target)
                    log.add(if (ok) "Tapped $label" else "Missed tap on $label")
                }

                "type" -> {
                    val ok = service.typeTextIntoNode(parsed.target, parsed.text)
                    log.add(if (ok) "Typed \"${parsed.text}\"" else "Could not type into #${parsed.target}")
                }

                "enter" -> {
                    val ok = service.triggerImeSubmitOnFocused()
                    log.add(if (ok) "Submitted search/input" else "Enter fallback")
                }

                "scroll_down" -> {
                    service.scrollScreen(down = true)
                    log.add("Scrolled down")
                }

                "scroll_up" -> {
                    service.scrollScreen(down = false)
                    log.add("Scrolled up")
                }

                "back" -> {
                    service.goBack()
                    log.add("Pressed Back")
                }

                "home" -> {
                    service.goHome()
                    log.add("Pressed Home")
                }

                else -> {
                    log.add("Stopped on action: ${parsed.action}")
                    break
                }
            }

            delay(1250L)
        }

        ttsManager.playSuccessChime()
        return AiResponse(
            text = "Voice Agent finished max steps.\nActions: ${log.joinToString(" → ")}",
            providerLabel = "Voice Agent (Cloud)"
        )
    }

    private fun tryWhatsAppFastLaunch(
        userGoal: String,
        log: MutableList<String>,
        onStatusUpdate: ((String) -> Unit)?
    ): Boolean {
        val m = Regex("""(?i)(?:to|for)\s+([A-Za-z0-9\s+]{2,28}?)\s+(?:saying|that|message|:)\s+(.+)$""").find(userGoal)
        if (m != null) {
            val contact = m.groupValues[1].trim()
            val msgBody = m.groupValues[2].trim()
            val phone = if (contact.replace(Regex("""[^0-9]"""), "").length >= 8) {
                contact
            } else {
                phoneEngine.lookupContactPhone(contact)
            }
            if (!phone.isNullOrBlank() && phoneEngine.openWhatsAppDeepLink(phone, msgBody)) {
                val note = "Opened WhatsApp chat with $contact"
                log.add(note)
                narrateStep(note, onStatusUpdate)
                return true
            }
        }
        val opened = phoneEngine.launchAppByPackageOrName("com.whatsapp")
        if (opened != null) {
            log.add(opened)
            narrateStep(opened, onStatusUpdate)
            return true
        }
        return false
    }

    private fun narrateStep(text: String, onStatusUpdate: ((String) -> Unit)?) {
        onStatusUpdate?.invoke(text)
        if (prefs.blindAccessibleMode || prefs.speakReplies) {
            ttsManager.playStepTick()
            ttsManager.speak(text)
        }
    }
}
