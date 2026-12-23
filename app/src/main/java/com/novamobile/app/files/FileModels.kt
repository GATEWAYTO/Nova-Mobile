package com.novamobile.app.files

data class GeneratedFile(
    val name: String,
    val localPath: String,
    val mimeType: String,
    val displayLocation: String,
    val sizeBytes: Long
) {
    fun extensionBadge(): String {
        val ext = name.substringAfterLast('.', "").uppercase()
        return if (ext.isNotBlank() && ext.length <= 5) ext else "FILE"
    }

    fun readableSize(): String {
        return when {
            sizeBytes >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.2f MB", sizeBytes / (1024.0 * 1024.0))
            sizeBytes >= 1024L -> String.format(java.util.Locale.US, "%.1f KB", sizeBytes / 1024.0)
            else -> "$sizeBytes B"
        }
    }
}

data class PendingGeneratedFile(
    val fileName: String,
    val content: String,
    val mimeType: String
)

data class AttachedDocument(
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val extractedText: String,
    val truncated: Boolean = false,
    val pageInfo: String = "",
    val isScannedPdf: Boolean = false,
    val base64Pdf: String? = null,
    val isImage: Boolean = false,
    val localImagePath: String? = null,
    val base64Jpeg: String? = null
) {
    fun extensionBadge(): String {
        if (isImage) return "IMG"
        val ext = fileName.substringAfterLast('.', "").uppercase()
        return if (ext.isNotBlank() && ext.length <= 5) ext else "DOC"
    }

    fun readableSize(): String {
        return when {
            sizeBytes >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.2f MB", sizeBytes / (1024.0 * 1024.0))
            sizeBytes >= 1024L -> String.format(java.util.Locale.US, "%.1f KB", sizeBytes / 1024.0)
            else -> "$sizeBytes B"
        }
    }

    fun summaryChipText(): String {
        val extra = if (pageInfo.isNotBlank()) " • $pageInfo" else ""
        return "[${extensionBadge()}] $fileName (${readableSize()}$extra)"
    }
}
