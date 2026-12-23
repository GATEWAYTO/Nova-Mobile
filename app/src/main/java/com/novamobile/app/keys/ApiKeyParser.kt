package com.novamobile.app.keys

data class ParsedKeysResult(
    val keysByProvider: Map<ApiProvider, List<String>>,
    val cloudflareAccountId: String?
)

object ApiKeyParser {

    private val GEMINI_REGEX = Regex("""\bAIza[0-9A-Za-z_\-]{20,64}\b""")
    private val GROQ_REGEX = Regex("""\bgsk_[0-9A-Za-z_\-]{20,120}\b""")
    private val OPENROUTER_REGEX = Regex("""\bsk-or-(?:v1-)?[0-9A-Za-z_\-]{20,160}\b""")
    private val ANTHROPIC_REGEX = Regex("""\bsk-ant-[0-9A-Za-z_\-]{20,160}\b""")
    private val XAI_REGEX = Regex("""\bxai-[0-9A-Za-z_\-]{20,160}\b""")
    private val OPENAI_REGEX = Regex("""\bsk-(?:proj-|svcacct-)?[0-9A-Za-z_\-]{20,160}\b""")
    private val HEX32_REGEX = Regex("""\b[0-9a-fA-F]{32}\b""")
    private val GENERIC_TOKEN_REGEX = Regex("""[0-9A-Za-z_\-]{30,80}""")

    fun parse(rawText: String): ParsedKeysResult {
        val found = LinkedHashMap<ApiProvider, LinkedHashSet<String>>()
        ApiProvider.values().forEach { found[it] = LinkedHashSet() }
        var cfAccountId: String? = null

        val lines = rawText.lines()
        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue

            val lower = line.lowercase()

            // 1. Detect Cloudflare Account ID & API Token from labeled/.env lines
            if (lower.contains("cloudflare") || lower.contains("cf_account") || lower.contains("cf_api")) {
                if (lower.contains("account")) {
                    HEX32_REGEX.find(line)?.let { cfAccountId = it.value }
                }
                if (lower.contains("token") || lower.contains("key")) {
                    val valuePart = extractAssignedValue(line)
                    if (valuePart != null && valuePart.length >= 24 && !valuePart.matches(HEX32_REGEX)) {
                        found[ApiProvider.CLOUDFLARE]?.add(valuePart)
                    } else {
                        GENERIC_TOKEN_REGEX.findAll(line).forEach { m ->
                            val v = m.value
                            if (!v.matches(HEX32_REGEX) && !v.contains("CLOUDFLARE", true)) {
                                found[ApiProvider.CLOUDFLARE]?.add(v)
                            }
                        }
                    }
                }
            }

            // 2. Prefix-based auto-classification (bare keys, CSV, .env, labeled lines)
            GEMINI_REGEX.findAll(line).forEach { found[ApiProvider.GEMINI]?.add(it.value) }
            GROQ_REGEX.findAll(line).forEach { found[ApiProvider.GROQ]?.add(it.value) }
            OPENROUTER_REGEX.findAll(line).forEach { found[ApiProvider.OPENROUTER]?.add(it.value) }
            ANTHROPIC_REGEX.findAll(line).forEach { found[ApiProvider.ANTHROPIC]?.add(it.value) }
            XAI_REGEX.findAll(line).forEach { found[ApiProvider.XAI]?.add(it.value) }

            OPENAI_REGEX.findAll(line).forEach { m ->
                val token = m.value
                if (!token.startsWith("sk-or-") && !token.startsWith("sk-ant-")) {
                    found[ApiProvider.OPENAI]?.add(token)
                }
            }
        }

        val cleanMap = found.mapValues { it.value.toList() }.filterValues { it.isNotEmpty() }
        return ParsedKeysResult(cleanMap, cfAccountId)
    }

    private fun extractAssignedValue(line: String): String? {
        val sepIndex = when {
            line.contains("=") -> line.indexOf('=')
            line.contains(":") -> line.indexOf(':')
            else -> -1
        }
        if (sepIndex < 0 || sepIndex >= line.length - 1) return null
        return line.substring(sepIndex + 1)
            .trim()
            .trim('"', '\'', ',', ';')
            .takeIf { it.isNotBlank() && !it.contains(" ") }
    }
}
