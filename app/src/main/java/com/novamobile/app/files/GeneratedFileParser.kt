package com.novamobile.app.files

import com.novamobile.app.data.ChatMessage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Pure-Kotlin helper that detects file creation requests, extracts downloadable files
 * (.py, .txt, .md, .html, .json, .csv, .kt, .java, .js, .cpp, .sh, .xml, etc.) from AI replies,
 * sanitizes filenames, and formats the full SQLite chat history for export.
 */
object GeneratedFileParser {

    private val SUPPORTED_EXTENSIONS = setOf(
        "txt", "py", "md", "html", "htm", "css", "js", "ts", "json", "csv",
        "xml", "kt", "java", "cpp", "c", "h", "sh", "bat", "sql", "yaml", "yml",
        "ini", "env", "log", "pdf", "zip"
    )

    private val LANG_TO_EXT = mapOf(
        "python" to "py", "py" to "py",
        "kotlin" to "kt", "kt" to "kt",
        "java" to "java",
        "javascript" to "js", "js" to "js",
        "typescript" to "ts", "ts" to "ts",
        "html" to "html", "htm" to "html",
        "css" to "css",
        "json" to "json",
        "csv" to "csv",
        "xml" to "xml",
        "cpp" to "cpp", "c++" to "cpp", "cc" to "cpp",
        "c" to "c",
        "bash" to "sh", "sh" to "sh", "shell" to "sh",
        "bat" to "bat", "cmd" to "bat",
        "sql" to "sql",
        "yaml" to "yaml", "yml" to "yml",
        "markdown" to "md", "md" to "md",
        "text" to "txt", "txt" to "txt", "plaintext" to "txt",
        "ini" to "ini", "env" to "env"
    )

    private val EXPLICIT_FILENAME_REGEX = Regex(
        """(?i)\b([A-Za-z0-9][A-Za-z0-9_\-.]{0,48}\.(?:txt|py|md|html|htm|css|js|ts|json|csv|xml|kt|java|cpp|c|h|sh|bat|sql|yaml|yml|ini|env|log|pdf|zip))\b"""
    )

    private val FENCED_BLOCK_REGEX = Regex(
        """```([^\n`]*)\n(.*?)```""",
        setOf(RegexOption.DOT_MATCHES_ALL)
    )

    private val HEADER_FILE_COMMENT_REGEX = Regex(
        """(?im)^(?:#|//|<!--|/\*|--)\s*(?:file(?:name)?\s*[:=]\s*)?([A-Za-z0-9][A-Za-z0-9_\-.]{0,48}\.(?:txt|py|md|html|htm|css|js|ts|json|csv|xml|kt|java|cpp|c|h|sh|bat|sql|yaml|yml|ini|env|log))\s*(?:-->|\*/)?\s*$"""
    )

    private val FILE_ACTION_KEYWORDS = listOf(
        "create file", "make file", "generate file", "save as", "save to file",
        "write a file", "give me a file", "give me file", "export as", "downloadable",
        "file banao", "file bana", "file do", "save kar"
    )

    fun wantsFileGeneration(userQuery: String): Boolean {
        val lower = userQuery.lowercase(Locale.ROOT)
        if (lower.contains("export chat") || lower.contains("export my chat")) return false
        if (EXPLICIT_FILENAME_REGEX.containsMatchIn(userQuery)) return true
        return FILE_ACTION_KEYWORDS.any { lower.contains(it) } ||
            Regex("""(?i)\.(?:txt|py|md|html|json|csv|kt|java|js|cpp|sh|xml)\s+file\b""").containsMatchIn(userQuery) ||
            Regex("""(?i)\b(?:txt|py|python|html|json|csv|markdown)\s+file\b""").containsMatchIn(userQuery)
    }

    fun isChatExportCommand(userQuery: String): Boolean {
        val lower = userQuery.lowercase(Locale.ROOT).trim()
        return lower == "export chat" ||
            lower == "export my chat" ||
            lower == "export chat history" ||
            lower == "save chat history" ||
            lower.contains("export chat as txt") ||
            lower.contains("export full chat") ||
            lower.contains("chat export karo")
    }

    fun extractRequestedFilename(userQuery: String): String? {
        val match = EXPLICIT_FILENAME_REGEX.find(userQuery) ?: return null
        return sanitizeFileName(match.groupValues[1])
    }

    fun sanitizeFileName(raw: String, fallbackExt: String = "txt"): String {
        val baseOnly = raw.trim()
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("""[^A-Za-z0-9._\-]"""), "_")
            .trim('.', '_', ' ')

        if (baseOnly.isEmpty()) return "nova_file.$fallbackExt"

        val ext = baseOnly.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return if (ext in SUPPORTED_EXTENSIONS && baseOnly.contains('.')) {
            baseOnly.take(64)
        } else {
            val cleanStem = baseOnly.substringBeforeLast('.').ifBlank { "nova_file" }.take(56)
            "$cleanStem.$fallbackExt"
        }
    }

    fun mimeTypeForFile(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when (ext) {
            "txt", "log", "md", "ini", "env" -> "text/plain"
            "html", "htm" -> "text/html"
            "css" -> "text/css"
            "csv" -> "text/csv"
            "json" -> "application/json"
            "xml" -> "text/xml"
            "pdf" -> "application/pdf"
            "zip" -> "application/zip"
            else -> "text/plain" // safe for FileProvider viewers; MediaStore uses octet-stream for non-.txt
        }
    }

    fun mediaStoreMimeTypeForFile(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when (ext) {
            "txt" -> "text/plain"
            "pdf" -> "application/pdf"
            "zip" -> "application/zip"
            else -> "application/octet-stream"
        }
    }

    fun wantsZipGeneration(userQuery: String): Boolean {
        val lower = userQuery.lowercase(Locale.ROOT)
        return (lower.contains(".zip") || Regex("""\bzip\b""").containsMatchIn(lower)) && (
            lower.contains("generate") ||
                lower.contains("create") ||
                lower.contains("make") ||
                lower.contains("build") ||
                lower.contains("give") ||
                lower.contains("package") ||
                lower.contains("bundle") ||
                lower.contains("banao") ||
                lower.contains("bana")
            )
    }

    fun wantsPdfGeneration(userQuery: String): Boolean {
        val lower = userQuery.lowercase(Locale.ROOT)
        return lower.contains("pdf") && (
            lower.contains("generate") ||
                lower.contains("create") ||
                lower.contains("make") ||
                lower.contains("build") ||
                lower.contains("export") ||
                lower.contains("save") ||
                lower.contains("give me") ||
                lower.contains("banao") ||
                lower.contains("bana")
            )
    }

    /**
     * Extracts downloadable files from an AI response:
     * - Parses fenced markdown code blocks (supporting ```python:calc.py, filename comments, or user prompt names)
     * - Avoids duplicates and ignores tiny inline shell hints unless user requested a file
     * - If user explicitly asked for a .txt/.md file and there is no code fence, saves the full text cleanly
     */
    fun extractFiles(
        aiText: String,
        userQuery: String,
        forceSaveAsFile: Boolean = false,
        maxFiles: Int = 5
    ): List<PendingGeneratedFile> {
        val results = mutableListOf<PendingGeneratedFile>()
        val usedNames = HashSet<String>()
        val rawRequested = extractRequestedFilename(userQuery)
        val userRequestedName = if (rawRequested?.endsWith(".zip", true) == true || rawRequested?.endsWith(".pdf", true) == true) {
            null
        } else {
            rawRequested
        }
        val userWantsFile = forceSaveAsFile || wantsFileGeneration(userQuery)

        val matches = FENCED_BLOCK_REGEX.findAll(aiText).toList()
        for ((index, m) in matches.withIndex()) {
            val infoLine = m.groupValues[1].trim()
            var body = m.groupValues[2].trimEnd()
            if (body.isBlank()) continue

            // Ignore tiny 1-line blocks unless the user explicitly requested a file
            if (!userWantsFile && body.length < 28 && !body.contains('\n')) continue

            val parsedInfo = parseFenceInfo(infoLine)
            var fileName = parsedInfo.first
            val langHint = parsedInfo.second

            // Check first 3 lines for `# filename: calc.py` or `// file: Main.kt`
            if (fileName == null) {
                val firstLines = body.lines().take(3).joinToString("\n")
                val commentMatch = HEADER_FILE_COMMENT_REGEX.find(firstLines)
                if (commentMatch != null) {
                    fileName = commentMatch.groupValues[1]
                }
            }

            // Use explicit filename from user query for the primary/first code block
            if (fileName == null && userRequestedName != null && index == 0) {
                fileName = userRequestedName
            }

            val ext = LANG_TO_EXT[langHint] ?: when {
                fileName != null -> fileName.substringAfterLast('.', "txt").lowercase(Locale.ROOT)
                body.contains("def ") && body.contains(":") -> "py"
                body.contains("<html") || body.contains("<!DOCTYPE html") -> "html"
                body.startsWith("{") && body.endsWith("}") -> "json"
                else -> "txt"
            }

            val rawName = fileName ?: if (matches.size == 1) {
                defaultNameForExt(ext)
            } else {
                "nova_part_${index + 1}.$ext"
            }

            val uniqueName = makeUniqueName(sanitizeFileName(rawName, ext), usedNames)
            usedNames.add(uniqueName)
            results.add(PendingGeneratedFile(uniqueName, body + "\n", mimeTypeForFile(uniqueName)))
        }

        // Handle unclosed fenced code block (common when a 0.5B local model hits max tokens mid-script)
        if (results.isEmpty() && aiText.contains("```")) {
            val openIdx = aiText.indexOf("```")
            val nlIdx = aiText.indexOf('\n', openIdx + 3)
            if (nlIdx != -1) {
                val infoLine = aiText.substring(openIdx + 3, nlIdx).trim()
                val body = aiText.substring(nlIdx + 1).trimEnd()
                if (body.isNotBlank() && (userWantsFile || body.length >= 28)) {
                    val parsedInfo = parseFenceInfo(infoLine)
                    val langHint = parsedInfo.second
                    val ext = LANG_TO_EXT[langHint] ?: userRequestedName?.substringAfterLast('.', "txt")?.lowercase(Locale.ROOT) ?: "txt"
                    val rawName = parsedInfo.first ?: userRequestedName ?: defaultNameForExt(ext)
                    val cleanName = sanitizeFileName(rawName, ext)
                    results.add(PendingGeneratedFile(cleanName, body + "\n", mimeTypeForFile(cleanName)))
                }
            }
        }

        // If user explicitly asked for a .txt/.md/code file with NO code fence, wrap the answer text
        if (results.isEmpty() && userWantsFile && aiText.isNotBlank()) {
            val targetName = userRequestedName ?: inferDefaultNameFromQuery(userQuery)
            val cleanName = sanitizeFileName(targetName, "txt")
            results.add(PendingGeneratedFile(cleanName, aiText.trim() + "\n", mimeTypeForFile(cleanName)))
        }

        return results.take(maxFiles)
    }

    private fun parseFenceInfo(info: String): Pair<String?, String> {
        if (info.isBlank()) return null to ""
        // Supports ```python:calc.py, ```python filename=calc.py, ```calc.py
        if (info.contains(':')) {
            val left = info.substringBefore(':').trim().lowercase(Locale.ROOT)
            val right = info.substringAfter(':').trim().trim('"', '\'')
            val fname = EXPLICIT_FILENAME_REGEX.find(right)?.groupValues?.get(1)
            return fname to left
        }
        val explicitInInfo = EXPLICIT_FILENAME_REGEX.find(info)?.groupValues?.get(1)
        val firstToken = info.split(Regex("""\s+""")).firstOrNull()?.lowercase(Locale.ROOT).orEmpty()
        return explicitInInfo to firstToken
    }

    private fun inferDefaultNameFromQuery(query: String): String {
        val low = query.lowercase(Locale.ROOT)
        return when {
            low.contains(".py") || low.contains("python") -> "nova_script.py"
            low.contains(".html") || low.contains("html") -> "nova_page.html"
            low.contains(".json") || low.contains("json") -> "nova_data.json"
            low.contains(".csv") || low.contains("csv") -> "nova_table.csv"
            low.contains(".md") || low.contains("markdown") -> "nova_notes.md"
            low.contains(".kt") || low.contains("kotlin") -> "NovaSnippet.kt"
            low.contains(".js") || low.contains("javascript") -> "nova_script.js"
            else -> "nova_note.txt"
        }
    }

    private fun defaultNameForExt(ext: String): String = when (ext) {
        "py" -> "nova_script.py"
        "kt" -> "NovaSnippet.kt"
        "java" -> "NovaSnippet.java"
        "js" -> "nova_script.js"
        "ts" -> "nova_script.ts"
        "html", "htm" -> "nova_page.html"
        "css" -> "nova_style.css"
        "json" -> "nova_data.json"
        "csv" -> "nova_table.csv"
        "xml" -> "nova_layout.xml"
        "cpp" -> "nova_program.cpp"
        "c" -> "nova_program.c"
        "sh" -> "nova_script.sh"
        "md" -> "nova_notes.md"
        else -> "nova_note.txt"
    }

    private fun makeUniqueName(name: String, used: Set<String>): String {
        if (name !in used) return name
        val stem = name.substringBeforeLast('.')
        val ext = name.substringAfterLast('.', "txt")
        var n = 2
        while ("${stem}_$n.$ext" in used) n++
        return "${stem}_$n.$ext"
    }

    fun formatChatExport(messages: List<ChatMessage>): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val sb = StringBuilder()
        sb.append("Nova Mobile — Full Chat History Export\n")
        sb.append("Exported: ").append(sdf.format(Date())).append("\n")
        sb.append("Messages: ").append(messages.size).append("\n")
        sb.append("========================================\n\n")

        for (msg in messages) {
            val timeStr = sdf.format(Date(msg.timestamp))
            val who = if (msg.role == "user") "USER" else "NOVA (${msg.sourceLabel.removePrefix("// ").trim()})"
            sb.append("[").append(timeStr).append("] ").append(who).append("\n")
            sb.append(msg.content.trim()).append("\n")
            if (msg.files.isNotEmpty()) {
                sb.append("Files: ").append(msg.files.joinToString(", ") { it.name }).append("\n")
            }
            sb.append("----------------------------------------\n\n")
        }
        return sb.toString()
    }
}
