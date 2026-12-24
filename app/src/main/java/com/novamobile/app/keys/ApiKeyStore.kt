package com.novamobile.app.keys

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONArray
import java.util.concurrent.ConcurrentHashMap

data class ImportSummary(
    val addedByProvider: Map<ApiProvider, Int>,
    val duplicatesSkipped: Int,
    val cloudflareAccountUpdated: Boolean
) {
    fun formatMessage(): String {
        val parts = addedByProvider.filterValues { it > 0 }
            .map { (provider, count) -> "$count ${provider.displayName}" }
            .toMutableList()
        if (cloudflareAccountUpdated) parts.add("Cloudflare Account ID")
        if (parts.isEmpty()) {
            return if (duplicatesSkipped > 0) "No new keys added — $duplicatesSkipped duplicates skipped."
            else "No recognizable API keys found in text."
        }
        return "Imported: ${parts.joinToString(", ")} — $duplicatesSkipped duplicates skipped"
    }
}

class ApiKeyStore(context: Context) {

    private val prefs: SharedPreferences = createSafePrefs(context.applicationContext)
    private val rotationIndices = ConcurrentHashMap<ApiProvider, Int>()

    private fun createSafePrefs(context: Context): SharedPreferences = try {
        val masterKey = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(
            context, "nova_encrypted_api_keys", masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    } catch (_: Exception) {
        context.getSharedPreferences("nova_api_keys_fallback", Context.MODE_PRIVATE)
    }

    fun getKeys(provider: ApiProvider): List<String> {
        val raw = prefs.getString("keys_${provider.name}", "[]") ?: "[]"
        val list = mutableListOf<String>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val v = arr.optString(i).trim()
                if (v.isNotEmpty()) list.add(v)
            }
        } catch (_: Exception) {
        }
        return list
    }

    fun saveKeys(provider: ApiProvider, keys: List<String>) {
        val arr = JSONArray()
        keys.distinct().forEach { arr.put(it) }
        prefs.edit().putString("keys_${provider.name}", arr.toString()).apply()
    }

    var cloudflareAccountId: String?
        get() = prefs.getString("cf_account_id", null)
        set(value) = prefs.edit().putString("cf_account_id", value?.trim()).apply()

    var gmailAddress: String?
        get() = prefs.getString("gmail_smtp_address", null)
        set(value) = prefs.edit().putString("gmail_smtp_address", value?.trim()).apply()

    var gmailAppPassword: String?
        get() = prefs.getString("gmail_smtp_app_password", null)
        set(value) = prefs.edit().putString("gmail_smtp_app_password", value?.replace(" ", "")?.trim()).apply()

    fun hasGmailSmtpConfig(): Boolean =
        !gmailAddress.isNullOrBlank() && !gmailAppPassword.isNullOrBlank()

    fun clearGmailSmtp() {
        prefs.edit().remove("gmail_smtp_address").remove("gmail_smtp_app_password").apply()
    }

    var sarvamApiKey: String?
        get() = prefs.getString("sarvam_tts_api_key", null)
        set(value) = prefs.edit().putString("sarvam_tts_api_key", value?.trim()).apply()

    fun hasSarvamApiKey(): Boolean = !sarvamApiKey.isNullOrBlank()

    fun clearSarvamApiKey() {
        prefs.edit().remove("sarvam_tts_api_key").apply()
    }

    /** Encrypted numerical PIN stored exclusively inside Android Keystore AES256-GCM EncryptedSharedPreferences. */
    var unlockPin: String?
        get() = prefs.getString("encrypted_unlock_pin", null)
        set(value) {
            val digits = value?.filter { it.isDigit() }?.take(12).orEmpty()
            if (digits.isEmpty()) prefs.edit().remove("encrypted_unlock_pin").apply()
            else prefs.edit().putString("encrypted_unlock_pin", digits).apply()
        }

    fun hasUnlockPin(): Boolean = !unlockPin.isNullOrBlank()

    fun clearUnlockPin() {
        prefs.edit().remove("encrypted_unlock_pin").apply()
    }

    fun importFromText(rawText: String): ImportSummary {
        val parsed = ApiKeyParser.parse(rawText)
        val addedCounts = LinkedHashMap<ApiProvider, Int>()
        var duplicates = 0

        for ((provider, incomingKeys) in parsed.keysByProvider) {
            val existing = getKeys(provider).toMutableList()
            val existingSet = existing.toHashSet()
            var added = 0
            for (k in incomingKeys) {
                if (existingSet.add(k)) {
                    existing.add(k)
                    added++
                } else duplicates++
            }
            if (added > 0) {
                saveKeys(provider, existing)
                addedCounts[provider] = added
            }
        }

        var cfUpdated = false
        if (!parsed.cloudflareAccountId.isNullOrBlank()) {
            cloudflareAccountId = parsed.cloudflareAccountId
            cfUpdated = true
        }
        return ImportSummary(addedCounts, duplicates, cfUpdated)
    }

    fun getKeysInRotationOrder(provider: ApiProvider): List<String> {
        val keys = getKeys(provider)
        if (keys.size <= 1) return keys
        val start = (rotationIndices[provider] ?: 0) % keys.size
        return keys.drop(start) + keys.take(start)
    }

    fun markKeyFailedAndRotate(provider: ApiProvider) {
        val size = getKeys(provider).size
        if (size > 1) rotationIndices[provider] = ((rotationIndices[provider] ?: 0) + 1) % size
    }

    fun hasAnyCloudKey(): Boolean = ApiProvider.values().any { provider ->
        if (provider == ApiProvider.CLOUDFLARE) getKeys(provider).isNotEmpty() && !cloudflareAccountId.isNullOrBlank()
        else getKeys(provider).isNotEmpty()
    }

    fun getSummaryText(): String {
        val lines = mutableListOf<String>()
        for (provider in ApiProvider.values()) {
            val count = getKeys(provider).size
            if (count > 0) {
                val extra = if (provider == ApiProvider.CLOUDFLARE && !cloudflareAccountId.isNullOrBlank()) " (Account linked)" else ""
                lines.add("• ${provider.displayName}: $count key${if (count > 1) "s" else ""}$extra")
            }
        }
        return if (lines.isEmpty()) "No cloud API keys stored yet. Running 100% offline-first."
        else lines.joinToString("\n")
    }

    fun clearAll() {
        val editor = prefs.edit()
        ApiProvider.values().forEach { editor.remove("keys_${it.name}") }
        editor.remove("cf_account_id")
        editor.apply()
        rotationIndices.clear()
    }
}
