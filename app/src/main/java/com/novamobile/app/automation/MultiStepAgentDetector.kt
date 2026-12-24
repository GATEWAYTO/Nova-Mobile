package com.novamobile.app.automation

import java.util.Locale

/**
 * Pure-Kotlin detector that classifies:
 * 1. Offline screen-reader commands ("read my screen", "screen padho")
 * 2. Automatic email write & send commands ("send email to ...", "write email and send")
 * 3. Multi-step UI automation commands (YouTube, WhatsApp, Instagram, Snapchat, etc.)
 *    which trigger automatic Local -> Cloud AI Agent override even when Local AI is active.
 * 4. Voice/text confirmations ("yes", "confirm", "haan") and cancellations ("no", "cancel").
 */
object MultiStepAgentDetector {

    private val ACTION_VERBS = listOf(
        "open", "search", "play", "click", "tap", "type", "send", "write",
        "scroll", "swipe", "select", "call", "message", "dm", "reply", "post",
        "kholo", "chalao", "bhejo", "likho", "dhundo"
    )

    private val CHAIN_WORDS = listOf(" and ", " then ", " aur ", " phir ", ",")

    private val AUTOMATION_APPS = mapOf(
        "whatsapp" to "com.whatsapp",
        "instagram" to "com.instagram.android",
        "insta" to "com.instagram.android",
        "snapchat" to "com.snapchat.android",
        "snap" to "com.snapchat.android",
        "youtube" to "com.google.android.youtube",
        "telegram" to "org.telegram.messenger",
        "gmail" to "com.google.android.gm",
        "chrome" to "com.android.chrome",
        "spotify" to "com.spotify.music",
        "maps" to "com.google.android.apps.maps",
        "play store" to "com.android.vending",
        "settings" to "com.android.settings"
    )

    private val RISKY_NODE_WORDS = listOf(
        "send", "delete", "remove", "pay", "purchase", "buy now",
        "transfer", "confirm payment", "bhejo", "uninstall", "erase"
    )

    fun isReadScreenQuery(query: String): Boolean {
        val low = query.lowercase(Locale.ROOT).trim()
        return low == "read screen" ||
            low == "read my screen" ||
            low == "read this screen" ||
            low == "screen padho" ||
            low == "screen read karo" ||
            low.contains("read aloud what is on screen") ||
            low.contains("what is written on screen") ||
            low.contains("screen par kya likha")
    }

    fun isEmailCommand(query: String): Boolean {
        val low = query.lowercase(Locale.ROOT)
        val mentionsEmail = low.contains("email") || low.contains("e-mail") || low.contains("gmail") ||
            Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""").containsMatchIn(query)
        val hasSendOrWrite = low.contains("send") || low.contains("mail") || low.contains("write") ||
            low.contains("compose") || low.contains("post") || low.contains("bhejo") || low.contains("likho")
        return mentionsEmail && hasSendOrWrite && !low.contains("what is email") && !low.contains("how does email")
    }

    fun extractEmailAddress(query: String): String? {
        return Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""").find(query)?.value
    }

    fun isMultiStepPhoneTask(query: String): Boolean {
        val low = query.lowercase(Locale.ROOT).trim()
        if (low.length < 6) return false
        // Exclude file/PDF/ZIP generation prompts so they go to the file pipeline
        if (low.contains(".pdf") || low.contains(".zip") || low.contains(".py") || low.contains(".txt")) return false

        val mentionsApp = AUTOMATION_APPS.keys.any { Regex("""\b${Regex.escape(it)}\b""").containsMatchIn(low) }
        val verbHits = ACTION_VERBS.count { Regex("""\b$it\b""").containsMatchIn(low) }
        val hasChain = CHAIN_WORDS.any { low.contains(it) }

        // Messaging on WhatsApp / Instagram / Snapchat / Telegram
        if (mentionsApp && (low.contains("message") || low.contains("send") || low.contains("dm") ||
                low.contains("search") || low.contains("play") || low.contains("bhejo") || low.contains("chalao"))
        ) {
            return true
        }
        // Any multi-step chained phone action ("open X and click Y", "scroll down and tap...")
        if (verbHits >= 2 && (mentionsApp || hasChain || low.contains("screen") || low.contains("button"))) {
            return true
        }
        if (mentionsApp && verbHits >= 1 && hasChain) return true
        return false
    }

    fun isConfirmReply(query: String): Boolean {
        val low = query.lowercase(Locale.ROOT).trim().trimEnd('.', '!')
        return low in setOf("yes", "yeah", "yep", "confirm", "send", "send it", "do it", "proceed", "ok", "okay", "haan", "ha", "bhej do", "kar do")
    }

    fun isCancelReply(query: String): Boolean {
        val low = query.lowercase(Locale.ROOT).trim().trimEnd('.', '!')
        return low in setOf("no", "nope", "cancel", "stop", "abort", "dont", "don't", "nahi", "mat bhejo", "ruko")
    }

    fun isRiskyLabel(label: String): Boolean {
        val low = label.lowercase(Locale.ROOT)
        return RISKY_NODE_WORDS.any { low.contains(it) }
    }

    fun resolveAppPackage(text: String): Pair<String, String>? {
        val low = text.lowercase(Locale.ROOT)
        for ((name, pkg) in AUTOMATION_APPS) {
            if (Regex("""\b${Regex.escape(name)}\b""").containsMatchIn(low)) {
                return name to pkg
            }
        }
        return null
    }
}
