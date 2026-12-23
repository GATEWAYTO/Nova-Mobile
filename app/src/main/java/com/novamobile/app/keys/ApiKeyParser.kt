package com.novamobile.app.keys

data class ParsedKeysResult(
    val keysByProvider: Map<ApiProvider, List<String>>,
    val cloudflareAccountId: String?,
    val skippedPlaceholders: Int = 0
)

object ApiKeyParser {
    private val GEMINI_REGEX = Regex("""\b(?:AIza[0-9A-Za-z_\-]{20,64}|AQ\.[0-9A-Za-z_\-\.]{20,120})\b""")
    private val GROQ_REGEX = Regex("""\bgsk_[0-9A-Za-z_\-]{20,120}\b""")
    private val OPENROUTER_REGEX = Regex("""\bsk-or-(?:v1-)?[0-9A-Za-z_\-]{20,160}\b""")
    private val ANTHROPIC_REGEX = Regex("""\bsk-ant-[0-9A-Za-z_\-]{20,160}\b""")
    private val XAI_REGEX = Regex("""\bxai-[0-9A-Za-z_\-]{20,160}\b""")
    private val OPENAI_REGEX = Regex("""\bsk-(?:proj-|svcacct-)?[0-9A-Za-z_\-]{20,160}\b""")
    private val CF_TOKEN_REGEX = Regex("""\bcfut_[0-9A-Za-z_\-]{20,120}\b""")
    private val HEX32_REGEX = Regex("""\b[0-9a-fA-F]{32}\b""")
    private val PLACEHOLDER_WORDS = listOf(
        "aapki-nayi-key", "your-key", "your_api_key", "replace-me", "placeholder", "xxxx"
    )

    fun parse(rawText: String): ParsedKeysResult {
        val found = LinkedHashMap<ApiProvider, LinkedHashSet<String>>()
        ApiProvider.values().forEach { found[it] = LinkedHashSet() }
        var cfAccountId: String? = null
        var skipped = 0
        var currentProvider: ApiProvider? = null
        var currentActive = true

        for (rawLine in rawText.lines()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("---") || line.startsWith("===") || line.startsWith("#")) {
                currentProvider = null
                currentActive = true
                continue
            }
            val lower = line.lowercase()

            if (lower.startsWith("provider:")) {
                val p = line.substringAfter(":").trim().uppercase()
                currentProvider = when {
                    p.contains("GEMINI") -> ApiProvider.GEMINI
                    p.contains("CLOUDFLARE") -> ApiProvider.CLOUDFLARE
                    p.contains("GROQ") -> ApiProvider.GROQ
                    p.contains("OPENROUTER") -> ApiProvider.OPENROUTER
                    p.contains("ANTHROPIC") || p.contains("CLAUDE") -> ApiProvider.ANTHROPIC
                    p.contains("XAI") || p.contains("GROK") -> ApiProvider.XAI
                    p.contains("OPENAI") -> ApiProvider.OPENAI
                    else -> null
                }
                continue
            }

            if (lower.startsWith("active:")) {
                val s = line.substringAfter(":").trim().lowercase()
                currentActive = s == "yes" || s == "true" || s == "1"
                continue
            }

            if (lower.startsWith("cloudflare account id:") || lower.contains("cf_account") ||
                (lower.contains("cloudflare") && lower.contains("account"))
            ) {
                HEX32_REGEX.find(line)?.let { cfAccountId = it.value }
                continue
            }

            if (lower.startsWith("model:") || lower.startsWith("exported:") || lower.startsWith("nova assistant")) {
                continue
            }

            if (lower.startsWith("api key:") || lower.startsWith("api_key:")) {
                if (!currentActive) continue
                val keyVal = line.substringAfter(":").trim().trim('"', '\'', ',', ';')
                if (isPlaceholder(keyVal)) {
                    skipped++
                    continue
                }
                val inferred = currentProvider ?: inferProviderFromPrefix(keyVal)
                if (inferred != null && keyVal.length >= 16) {
                    found[inferred]?.add(keyVal)
                }
                continue
            }

            // Support .env style CLOUDFLARE_API_TOKEN=... / CF_API_TOKEN=...
            if ((lower.contains("cloudflare") || lower.contains("cf_api")) &&
                (lower.contains("token") || lower.contains("key"))
            ) {
                val assigned = extractAssignedValue(line)
                if (assigned != null && assigned.length >= 20 && !assigned.matches(HEX32_REGEX)) {
                    if (isPlaceholder(assigned)) skipped++ else found[ApiProvider.CLOUDFLARE]?.add(assigned)
                }
            }

            GEMINI_REGEX.findAll(line).forEach { if (!isPlaceholder(it.value)) found[ApiProvider.GEMINI]?.add(it.value) }
            GROQ_REGEX.findAll(line).forEach { if (!isPlaceholder(it.value)) found[ApiProvider.GROQ]?.add(it.value) }
            CF_TOKEN_REGEX.findAll(line).forEach { if (!isPlaceholder(it.value)) found[ApiProvider.CLOUDFLARE]?.add(it.value) }
            OPENROUTER_REGEX.findAll(line).forEach { if (isPlaceholder(it.value)) skipped++ else found[ApiProvider.OPENROUTER]?.add(it.value) }
            ANTHROPIC_REGEX.findAll(line).forEach { if (!isPlaceholder(it.value)) found[ApiProvider.ANTHROPIC]?.add(it.value) }
            XAI_REGEX.findAll(line).forEach { if (!isPlaceholder(it.value)) found[ApiProvider.XAI]?.add(it.value) }
            OPENAI_REGEX.findAll(line).forEach { m ->
                if (!m.value.startsWith("sk-or-") && !m.value.startsWith("sk-ant-")) {
                    if (isPlaceholder(m.value)) skipped++ else found[ApiProvider.OPENAI]?.add(m.value)
                }
            }
        }
        return ParsedKeysResult(
            found.mapValues { it.value.toList() }.filterValues { it.isNotEmpty() },
            cfAccountId,
            skipped
        )
    }

    private fun extractAssignedValue(line: String): String? {
        val sep = when {
            line.contains("=") -> line.indexOf('=')
            line.contains(":") -> line.indexOf(':')
            else -> -1
        }
        if (sep < 0 || sep >= line.length - 1) return null
        return line.substring(sep + 1)
            .trim()
            .trim('"', '\'', ',', ';')
            .takeIf { it.isNotBlank() && !it.contains(" ") }
    }

    private fun inferProviderFromPrefix(k: String): ApiProvider? = when {
        k.startsWith("AIza") || k.startsWith("AQ.") -> ApiProvider.GEMINI
        k.startsWith("gsk_") -> ApiProvider.GROQ
        k.startsWith("cfut_") -> ApiProvider.CLOUDFLARE
        k.startsWith("sk-or-") -> ApiProvider.OPENROUTER
        k.startsWith("sk-ant-") -> ApiProvider.ANTHROPIC
        k.startsWith("xai-") -> ApiProvider.XAI
        k.startsWith("sk-") -> ApiProvider.OPENAI
        else -> null
    }

    private fun isPlaceholder(k: String): Boolean {
        val low = k.lowercase()
        return PLACEHOLDER_WORDS.any { low.contains(it) } || k.length < 16
    }
}
