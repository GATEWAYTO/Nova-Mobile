package com.novamobile.app.automation

import java.util.Locale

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
        "settings" to "com.android.settings",
        "gemini" to "com.google.android.apps.bard",
        "gpay" to "com.google.android.apps.nbu.paisa.user",
        "phonepe" to "com.phonepe.app",
        "paytm" to "net.one97.paytm"
    )

    private val RISKY_NODE_WORDS = listOf(
        "send", "delete", "remove", "pay", "pay now", "proceed to pay", "purchase", "buy now",
        "place order", "confirm order", "checkout", "transfer", "send money", "confirm payment",
        "upi", "bhejo", "uninstall", "erase", "format"
    )

    private val PAYMENT_INTENT_WORDS = listOf(
        "pay ", "payment", "send money", "transfer money", "upi", "gpay", "google pay",
        "phonepe", "paytm", "buy now", "place order", "checkout", "paise bhejo"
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

    fun isNumberedScreenQuery(query: String): Boolean {
        val low = query.lowercase(Locale.ROOT).trim()
        return low.contains("number screen") ||
            low.contains("screen numbers") ||
            low.contains("show buttons") ||
            low.contains("list buttons") ||
            low.contains("what can i tap") ||
            low.contains("what buttons are on screen") ||
            low.contains("screen buttons")
    }

    fun isUnlockPhoneCommand(query: String): Boolean {
        val low = query.lowercase(Locale.ROOT).trim()
        return low == "unlock" ||
            low == "unlock phone" ||
            low == "unlock my phone" ||
            low == "open lock" ||
            low == "phone unlock karo" ||
            low == "lock kholo" ||
            low.contains("put my phone password") ||
            low.contains("enter my phone password") ||
            low.contains("enter my pin")
    }

    fun isGeminiNotebookCommand(query: String): Boolean {
        val low = query.lowercase(Locale.ROOT).trim()
        return low.startsWith("ask gemini") ||
            low.startsWith("gemini se pucho") ||
            low.contains("in gemini notebook") ||
            low.contains("nova mobile notebook") ||
            low.contains("open gemini notebook") ||
            low.contains("chat with gemini")
    }

    fun extractGeminiNotebookPrompt(query: String): String {
        return query.replaceFirst(
            Regex("""(?i)^(ask\s+gemini(?:\s+to|\s+about)?|gemini\s+se\s+pucho|open\s+gemini\s+notebook(?:\s+and\s+ask)?|chat\s+with\s+gemini(?:\s+about)?)\s*"""),
            ""
        ).trim()
    }

    fun isOpenDownloadedPdfCommand(query: String): Boolean {
        val low = query.lowercase(Locale.ROOT).trim()
        val hasPdf = low.contains("pdf")
        val hasDl = low.contains("download") || low.contains("latest") || low.contains("recent")
        val hasAction = low.contains("open") || low.contains("read") || low.contains("show") || low.contains("kholo") || low.contains("padho")
        return hasPdf && hasDl && hasAction
    }

    fun extractDirectTapTarget(query: String): String? {
        val m = Regex("""(?i)^(?:tap|click|press|touch)\s+(?:on\s+)?(?:number\s+|item\s+|button\s+)?(.{1,40})$""").find(query.trim())
            ?: return null
        val target = m.groupValues[1].trim().trimEnd('.', '!')
        if (target.contains(" and ") || target.contains(" then ")) return null
        return target
    }

    fun isPaymentOrSensitiveIntent(query: String): Boolean {
        val low = " ${query.lowercase(Locale.ROOT)} "
        return PAYMENT_INTENT_WORDS.any { low.contains(it) }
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
        if (low.contains(".pdf") || low.contains(".zip") || low.contains(".py") || low.contains(".txt")) return false

        val mentionsApp = AUTOMATION_APPS.keys.any { Regex("""\b${Regex.escape(it)}\b""").containsMatchIn(low) }
        val verbHits = ACTION_VERBS.count { Regex("""\b$it\b""").containsMatchIn(low) }
        val hasChain = CHAIN_WORDS.any { low.contains(it) }

        if (mentionsApp && (low.contains("message") || low.contains("send") || low.contains("dm") ||
                low.contains("search") || low.contains("play") || low.contains("bhejo") || low.contains("chalao") ||
                low.contains("pay") || low.contains("transfer"))
        ) {
            return true
        }
        if (verbHits >= 2 && (mentionsApp || hasChain || low.contains("screen") || low.contains("button"))) {
            return true
        }
        if (mentionsApp && verbHits >= 1 && hasChain) return true
        return false
    }

    fun isConfirmReply(query: String): Boolean {
        val low = query.lowercase(Locale.ROOT).trim().trimEnd('.', '!')
        return low in setOf(
            "yes", "yes proceed", "yes, proceed", "yeah", "yep", "confirm", "approved",
            "send", "send it", "do it", "proceed", "ok", "okay", "haan", "ha", "bhej do", "kar do"
        )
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
