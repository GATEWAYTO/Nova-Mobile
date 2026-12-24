package com.novamobile.app.automation

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.novamobile.app.data.PrefsManager
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * Human-like Accessibility controller for the Gemini app's Notebooks section ("Nova Mobile" notebook).
 * Copies the user's prompt to clipboard, opens the dedicated notebook/chat (or creates "Nova Mobile"
 * if missing), submits the question, and reads back any visible answer.
 */
object GeminiNotebookHelper {

    private const val GEMINI_PKG = "com.google.android.apps.bard"
    private const val NOTEBOOK_APP_PKG = "com.google.android.apps.labs.language.tailwind"

    fun copyPromptToClipboard(context: Context, prompt: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("Nova Gemini Prompt", prompt))
    }

    suspend fun askInDedicatedGeminiNotebook(
        context: Context,
        prompt: String,
        onStatusUpdate: ((String) -> Unit)? = null
    ): String {
        val prefs = PrefsManager(context)
        val notebookName = prefs.geminiNotebookName.ifBlank { "Nova Mobile" }
        val savedUrl = prefs.geminiDedicatedUrl.trim()
        val cleanPrompt = prompt.trim()

        if (cleanPrompt.isNotBlank()) {
            copyPromptToClipboard(context, cleanPrompt)
        }

        if (savedUrl.startsWith("http://") || savedUrl.startsWith("https://")) {
            onStatusUpdate?.invoke("Opening dedicated Gemini thread...")
            val opened = try {
                val viewIntent = Intent(Intent.ACTION_VIEW, Uri.parse(savedUrl)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(viewIntent)
                true
            } catch (_: Exception) { false }

            val service = NovaAccessibilityService.instance
            if (opened && service != null && cleanPrompt.isNotBlank()) {
                delay(2400L)
                val typed = tryTypeAndSendPrompt(service, cleanPrompt)
                if (typed) {
                    onStatusUpdate?.invoke("Waiting for Gemini reply...")
                    delay(4500L)
                    val screenRead = service.readScreenText(1600)
                    return "Sent your question to your dedicated Gemini thread. Visible response:\n$screenRead"
                }
            }
            return if (opened) {
                "Opened your dedicated Gemini thread and copied your prompt to the clipboard. Paste and tap Send if needed."
            } else {
                "Could not open saved Gemini URL ($savedUrl). Check the URL in Settings."
            }
        }

        val pm = context.packageManager
        val launchIntent = pm.getLaunchIntentForPackage(GEMINI_PKG)
            ?: pm.getLaunchIntentForPackage(NOTEBOOK_APP_PKG)
        if (launchIntent == null) {
            return "Google Gemini app is not installed on this phone. Install Gemini or save your dedicated Gemini chat URL in Settings."
        }

        onStatusUpdate?.invoke("Opening Gemini → Notebooks → $notebookName...")
        try {
            context.startActivity(launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            return "Could not launch Gemini app: ${e.message}"
        }

        val service = NovaAccessibilityService.instance
            ?: return "Opened Gemini app and copied your prompt to clipboard. Enable Nova Assistive Hands-Free in Accessibility so Nova can auto-open the \"$notebookName\" notebook."

        delay(1800L)

        val nbTab = service.clickNodeByLabel("Notebooks") ?: service.clickNodeByLabel("Notebook")
        if (nbTab != null) {
            delay(1300L)
        } else {
            val menu = service.clickNodeByLabel("Open navigation drawer")
                ?: service.clickNodeByLabel("Menu")
                ?: service.clickNodeByLabel("Navigation")
            if (menu != null) {
                delay(900L)
                service.clickNodeByLabel("Notebooks") ?: service.clickNodeByLabel("Notebook")
                delay(1200L)
            }
        }

        val existingNb = service.clickNodeByLabel(notebookName)
        if (existingNb != null) {
            delay(1400L)
        } else {
            onStatusUpdate?.invoke("Creating \"$notebookName\" notebook...")
            val createBtn = service.clickNodeByLabel("New notebook")
                ?: service.clickNodeByLabel("Create new")
                ?: service.clickNodeByLabel("Create")
            if (createBtn != null) {
                delay(1200L)
                val nodes = service.dumpInteractiveNodes()
                val titleInput = nodes.firstOrNull { it.editable }
                if (titleInput != null) {
                    service.typeTextIntoNode(titleInput.id, notebookName)
                    delay(400L)
                    service.clickNodeByLabel("Save")
                        ?: service.clickNodeByLabel("Create")
                        ?: service.triggerImeSubmitOnFocused()
                    delay(1200L)
                }
            }
        }

        if (cleanPrompt.isNotBlank()) {
            onStatusUpdate?.invoke("Asking inside $notebookName...")
            val sent = tryTypeAndSendPrompt(service, cleanPrompt)
            if (sent) {
                delay(4500L)
                val screenText = service.readScreenText(1600)
                return "Asked in Gemini's \"$notebookName\" notebook. Screen readout:\n$screenText"
            }
        }

        return "Opened Gemini targeting the \"$notebookName\" notebook and copied your prompt to clipboard. Tap the input box to paste if Gemini's layout changed."
    }

    private suspend fun tryTypeAndSendPrompt(service: NovaAccessibilityService, prompt: String): Boolean {
        val nodes = service.dumpInteractiveNodes(maxNodes = 45, maxDepth = 16)
        val inputNode = nodes.lastOrNull { it.editable }
            ?: nodes.firstOrNull { n ->
                val l = n.label.lowercase(Locale.ROOT)
                l.contains("ask") || l.contains("enter a prompt") || l.contains("message") || l.contains("type")
            }
            ?: return false

        val typed = service.typeTextIntoNode(inputNode.id, prompt)
        if (!typed) return false
        delay(500L)
        val sendBtn = service.clickNodeByLabel("Send")
            ?: service.clickNodeByLabel("Submit")
        if (sendBtn != null) return true
        return service.triggerImeSubmitOnFocused()
    }
}
