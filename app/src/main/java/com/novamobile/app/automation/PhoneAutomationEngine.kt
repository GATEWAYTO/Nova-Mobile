package com.novamobile.app.automation

import android.Manifest
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.novamobile.app.data.NovaDatabaseHelper
import java.net.URLEncoder
import java.util.Locale

enum class MediaTarget {
    AUDIO,
    YOUTUBE
}

data class MediaPlayRequest(
    val query: String,
    val target: MediaTarget,
    val mediaFocus: String
)

class PhoneAutomationEngine(private val context: Context, private val db: NovaDatabaseHelper) {

    companion object {
        const val PKG_SPOTIFY = "com.spotify.music"
        const val PKG_YT_MUSIC = "com.google.android.apps.youtube.music"
        const val PKG_YOUTUBE = "com.google.android.youtube"

        const val MEDIA_FOCUS_AUDIO = "vnd.android.cursor.item/audio"
        const val MEDIA_FOCUS_ANY = "vnd.android.cursor.item/*"

        private val AUDIO_KEYWORDS = Regex(
            """\b(song|songs|music|gaana|gane|gana|audio|podcast|podcasts|track|tracks|album|albums|playlist|radio|fm|bhajan|ghazal|qawwali|beats|lofi|lo-fi|audiobook|mp3)\b""",
            RegexOption.IGNORE_CASE
        )

        private val GAME_EXCLUSION = Regex(
            """\b(game|games|chess|ludo|pubg|bgmi|free\s*fire|minecraft|sudoku|roblox|candy\s*crush|subway\s*surfers|tic\s*tac\s*toe|fortnite|gta|valorant|call\s+of\s+duty|cod|carrom|snake|puzzle|quiz)\b""",
            RegexOption.IGNORE_CASE
        )

        private val NON_MEDIA_PLAY_PREFIX = Regex(
            """^(?:store|pause|/pause|with|a\s+role|the\s+role|role|along|fair|pretend|dead|safe|dumb|hard\s+to\s+get|devil'?s\s+advocate|around|back\s+speed)\b""",
            RegexOption.IGNORE_CASE
        )

        private val NON_MEDIA_DEVICE_WORDS = Regex(
            """\b(flashlight|torch|wifi|wi-fi|bluetooth|hotspot|alarm|timer|camera|fan|light|lights|ac|tv|geyser|motor|pump|location|gps|data|internet|aeroplane|airplane|mode|dnd)\b""",
            RegexOption.IGNORE_CASE
        )

        private val CHAINED_ACTION_REGEX = Regex(
            """\b(?:and|then|aur|phir)\s+(?:open|send|message|dm|search|play|tap|click|type|write|scroll|swipe|call|pay|transfer|pause|stop|close|go|turn|set|raise|lower|mute|increase|decrease|bhejo|kholo|likho|band|karo)\b""",
            RegexOption.IGNORE_CASE
        )

        private val LEADING_PLAY_REGEX = Regex("""^(?:please\s+)?(?:play|chalao|chala\s+do)\s+(.+)$""", RegexOption.IGNORE_CASE)
        private val TRAILING_CHALAO_REGEX = Regex("""^(?:please\s+)?(.+?)\s+(?:chalao|chala\s+do)$""", RegexOption.IGNORE_CASE)
        private val SPLIT_CHALAO_REGEX = Regex("""^(?:please\s+)?(?:koi\s+)?(gaana|gane|gana|song|songs|music|audio|podcast|video|videos)\s+(?:chalao|chala\s+do)\s+(.+)$""", RegexOption.IGNORE_CASE)

        /**
         * Pure-Kotlin parser for generic single-step "play ..." and "chalao ..." media commands
         * without a named app. Excludes multi-step chained commands, game requests, and device toggles.
         */
        fun parseMediaPlayCommand(rawQuery: String): MediaPlayRequest? {
            val cleaned = rawQuery.trim().trimEnd('.', '!', '?').trim()
            if (cleaned.length < 5) return null
            if (MultiStepAgentDetector.isMultiStepPhoneTask(cleaned)) return null
            if (CHAINED_ACTION_REGEX.containsMatchIn(cleaned)) return null

            var isAudioHintFromSplit = false
            val extractedRaw: String = run {
                val split = SPLIT_CHALAO_REGEX.find(cleaned)
                if (split != null) {
                    val mediaWord = split.groupValues[1].lowercase(Locale.ROOT)
                    isAudioHintFromSplit = AUDIO_KEYWORDS.containsMatchIn(mediaWord)
                    split.groupValues[2].trim()
                } else {
                    val lead = LEADING_PLAY_REGEX.find(cleaned)
                    if (lead != null) {
                        lead.groupValues[1].trim()
                    } else {
                        val trail = TRAILING_CHALAO_REGEX.find(cleaned) ?: return null
                        trail.groupValues[1].trim()
                    }
                }
            }

            if (extractedRaw.isBlank()) return null
            if (NON_MEDIA_PLAY_PREFIX.containsMatchIn(extractedRaw)) return null
            if (GAME_EXCLUSION.containsMatchIn(extractedRaw)) return null
            if (NON_MEDIA_DEVICE_WORDS.containsMatchIn(extractedRaw) && cleaned.contains("chalao", ignoreCase = true)) {
                return null
            }

            val isAudio = isAudioHintFromSplit || AUDIO_KEYWORDS.containsMatchIn(extractedRaw)

            // Strip conversational filler like "me something about ..." while keeping real subject/keywords
            val strippedQuery = extractedRaw
                .replaceFirst(Regex("""^(?:for\s+me|me|us|mera|mere|meri|koi)\s+""", RegexOption.IGNORE_CASE), "")
                .replaceFirst(Regex("""^(?:please|zara|ek|accha|achha|badhiya)\s+""", RegexOption.IGNORE_CASE), "")
                .replaceFirst(Regex("""^(?:something|anything)\s+(?:about|on|regarding|from|of)\s+""", RegexOption.IGNORE_CASE), "")
                .replaceFirst(Regex("""^(?:(?:a|an|the|some)\s+)?(?:video|videos|clip)\s+(?:about|on|of|for)\s+""", RegexOption.IGNORE_CASE), "")
                .replaceFirst(Regex("""^(?:some|a|an)\s+""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""\s+please$""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""\s+"""), " ")
                .trim()

            if (strippedQuery.length < 2) return null
            if (strippedQuery.lowercase(Locale.ROOT) in setOf("me", "us", "it", "this", "that", "something", "anything", "some", "the")) {
                return null
            }
            if (NON_MEDIA_PLAY_PREFIX.containsMatchIn(strippedQuery)) return null
            if (GAME_EXCLUSION.containsMatchIn(strippedQuery)) return null

            return MediaPlayRequest(
                query = strippedQuery,
                target = if (isAudio) MediaTarget.AUDIO else MediaTarget.YOUTUBE,
                mediaFocus = if (isAudio) MEDIA_FOCUS_AUDIO else MEDIA_FOCUS_ANY
            )
        }
    }

    fun tryHandleCommand(rawQuery: String): String? {
        val q = rawQuery.trim()
        val lower = q.lowercase(Locale.ROOT)

        if (lower.contains("flashlight") || lower.contains("torch")) {
            val turnOn = lower.contains("on") || lower.contains("jalao") || lower.contains("chalu")
            val turnOff = lower.contains("off") || lower.contains("band")
            if (turnOn || turnOff) return setFlashlight(turnOn)
        }
        if ((lower.contains("wifi") || lower.contains("wi-fi")) && (lower.contains("on") || lower.contains("off") || lower.contains("toggle") || lower.contains("open"))) {
            return handleWifi(lower.contains("on"))
        }
        if (lower.contains("volume")) return handleVolume(lower)
        if (lower.contains("battery")) return readBatteryStatus()
        if (lower.contains("storage") || lower.contains("free space")) return readStorageStatus()

        val timerMatch = Regex("""(?:set\s+)?timer\s+(?:for\s+)?(\d+)\s*(second|sec|minute|min|hour|hr)""").find(lower)
        if (timerMatch != null) {
            val amount = timerMatch.groupValues[1].toIntOrNull() ?: 1
            val unit = timerMatch.groupValues[2]
            val secs = when { unit.startsWith("hr") || unit.startsWith("hour") -> amount * 3600; unit.startsWith("min") -> amount * 60; else -> amount }
            return setTimer(secs, "$amount $unit")
        }

        val alarmMatch = Regex("""(?:set\s+)?alarm\s+(?:for|at)\s+(\d{1,2})(?::(\d{2}))?\s*(am|pm)?""").find(lower)
        if (alarmMatch != null) {
            var hour = alarmMatch.groupValues[1].toIntOrNull() ?: 7
            val minute = alarmMatch.groupValues[2].toIntOrNull() ?: 0
            val ampm = alarmMatch.groupValues[3]
            if (ampm == "pm" && hour in 1..11) hour += 12
            if (ampm == "am" && hour == 12) hour = 0
            return setAlarm(hour.coerceIn(0, 23), minute.coerceIn(0, 59))
        }

        if (lower.startsWith("remember ") || lower.startsWith("save note ") || lower.startsWith("take a note ") || lower.startsWith("note ")) {
            val noteBody = q.replaceFirst(Regex("""(?i)^(remember\s+to|remember|save\s+note|take\s+a\s+note|note)\s*"""), "").trim()
            if (noteBody.isNotBlank()) { db.addNote(noteBody); return "Saved offline note: \"$noteBody\"" }
        }
        if (lower.contains("show my notes") || lower.contains("read my notes") || lower == "notes" || lower == "my notes") {
            val notes = db.getAllNotes()
            return if (notes.isEmpty()) "You don't have any offline notes saved yet."
            else "Your saved notes:\n" + notes.take(10).mapIndexed { i, n -> "${i + 1}. ${n.text}" }.joinToString("\n")
        }
        if (lower.contains("clear my notes") || lower.contains("delete all notes")) return "Cleared ${db.clearAllNotes()} saved notes."

        if (lower == "go home" || lower == "home screen") {
            return if (NovaAccessibilityService.instance?.goHome() == true) "Going to Home screen." else "Enable Nova Accessibility Service first."
        }
        if (lower == "go back") {
            return if (NovaAccessibilityService.instance?.goBack() == true) "Navigated back." else "Enable Nova Accessibility Service first."
        }
        if (lower == "open notifications" || lower == "show notifications") {
            return if (NovaAccessibilityService.instance?.openNotifications() == true) "Opened notification shade." else "Enable Nova Assistive Hands-Free first."
        }
        if (lower == "open quick settings" || lower == "quick settings") {
            return if (NovaAccessibilityService.instance?.openQuickSettings() == true) "Opened Quick Settings." else "Enable Nova Assistive Hands-Free first."
        }
        if (lower == "open recents" || lower == "recent apps") {
            return if (NovaAccessibilityService.instance?.openRecents() == true) "Opened recent apps." else "Enable Nova Assistive Hands-Free first."
        }

        val callMatch = Regex("""^(?:call|dial|phone)\s+(.{2,36})$""").find(lower)
        if (callMatch != null && !lower.contains(" and ") && !lower.contains("whatsapp")) {
            val target = callMatch.groupValues[1].trim()
            return placeCallOrDial(target)
        }

        // Only handle simple single-step "open <app>" here; multi-step "open X and ..." goes to VoiceAgentController
        val openAppMatch = Regex("""^(?:open|launch|start)\s+([a-zA-Z0-9\s.+_-]{2,26})$""").find(lower)
        if (openAppMatch != null && !MultiStepAgentDetector.isMultiStepPhoneTask(q)) {
            val targetName = openAppMatch.groupValues[1].trim()
            if (targetName != "nova" && !targetName.startsWith("nova ")) {
                launchAppByName(targetName)?.let { return it }
            }
        }

        // Generic single-step "play ..." / "chalao ..." commands without a named app
        parseMediaPlayCommand(q)?.let { request ->
            return playMediaFromSearch(request)
        }
        return null
    }

    private fun playMediaFromSearch(request: MediaPlayRequest): String {
        val pm = context.packageManager
        val preferredPackages = if (request.target == MediaTarget.AUDIO) {
            listOf(PKG_SPOTIFY, PKG_YT_MUSIC, PKG_YOUTUBE)
        } else {
            listOf(PKG_YOUTUBE)
        }

        fun friendlyName(pkg: String): String = when (pkg) {
            PKG_SPOTIFY -> "Spotify"
            PKG_YT_MUSIC -> "YouTube Music"
            PKG_YOUTUBE -> "YouTube"
            else -> "media player"
        }

        for (pkg in preferredPackages) {
            val searchIntent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(MediaStore.EXTRA_MEDIA_FOCUS, request.mediaFocus)
                putExtra(SearchManager.QUERY, request.query)
                setPackage(pkg)
            }
            if (searchIntent.resolveActivity(pm) != null) {
                try {
                    context.startActivity(searchIntent)
                    NovaAccessibilityService.instance?.armPendingMediaAutoPlay(
                        query = request.query,
                        preferredPackages = setOf(pkg)
                    )
                    return "Searching \"${request.query}\" on ${friendlyName(pkg)} to play."
                } catch (_: Exception) {
                    // Try next media app or fallback URI
                }
            }
        }

        if (request.target == MediaTarget.AUDIO) {
            val genericIntent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(MediaStore.EXTRA_MEDIA_FOCUS, request.mediaFocus)
                putExtra(SearchManager.QUERY, request.query)
            }
            val resolved = genericIntent.resolveActivity(pm)
            if (resolved != null) {
                try {
                    context.startActivity(genericIntent)
                    NovaAccessibilityService.instance?.armPendingMediaAutoPlay(
                        query = request.query,
                        preferredPackages = setOf(resolved.packageName)
                    )
                    return "Searching \"${request.query}\" in your media player to play."
                } catch (_: Exception) {
                    // Fall through to YouTube search URI
                }
            }
        }

        // Direct YouTube search URI fallback (app first, then browser)
        val encoded = URLEncoder.encode(request.query, "UTF-8")
        val ytUri = Uri.parse("https://www.youtube.com/results?search_query=$encoded")
        val ytAppIntent = Intent(Intent.ACTION_VIEW, ytUri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            setPackage(PKG_YOUTUBE)
        }
        if (ytAppIntent.resolveActivity(pm) != null) {
            try {
                context.startActivity(ytAppIntent)
                NovaAccessibilityService.instance?.armPendingMediaAutoPlay(
                    query = request.query,
                    preferredPackages = setOf(PKG_YOUTUBE)
                )
                return "Opened YouTube search for \"${request.query}\"."
            } catch (_: Exception) {
                // Fall through to browser
            }
        }

        return try {
            context.startActivity(Intent(Intent.ACTION_VIEW, ytUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            "Opened YouTube search for \"${request.query}\" in your browser."
        } catch (e: Exception) {
            "Could not open a media app to play \"${request.query}\": ${e.message}"
        }
    }

    fun launchAppByPackageOrName(nameOrPkg: String): String? {
        val pm = context.packageManager
        val directIntent = pm.getLaunchIntentForPackage(nameOrPkg.trim())
        if (directIntent != null) {
            return try {
                context.startActivity(directIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                "Opening $nameOrPkg."
            } catch (e: Exception) {
                "Could not open $nameOrPkg: ${e.message}"
            }
        }
        val mapped = MultiStepAgentDetector.resolveAppPackage(nameOrPkg)
        if (mapped != null) {
            val mappedIntent = pm.getLaunchIntentForPackage(mapped.second)
            if (mappedIntent != null) {
                return try {
                    context.startActivity(mappedIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    "Opening ${mapped.first}."
                } catch (_: Exception) { null }
            }
        }
        return launchAppByName(nameOrPkg)
    }

    fun lookupContactPhone(contactName: String): String? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return null
        }
        val clean = contactName.trim()
        if (clean.length < 2) return null
        return try {
            val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            )
            context.contentResolver.query(
                uri,
                projection,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
                arrayOf("%$clean%"),
                null
            )?.use { c ->
                if (c.moveToFirst()) c.getString(1)?.replace(Regex("""[^0-9+]"""), "") else null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun openWhatsAppDeepLink(phoneDigits: String, message: String): Boolean {
        val cleanPhone = phoneDigits.replace(Regex("""[^0-9]"""), "")
        if (cleanPhone.length < 7) return false
        return try {
            val encodedMsg = URLEncoder.encode(message, "UTF-8")
            val uri = Uri.parse("https://api.whatsapp.com/send?phone=$cleanPhone&text=$encodedMsg")
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                setPackage("com.whatsapp")
            }
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            try {
                val encodedMsg = URLEncoder.encode(message, "UTF-8")
                val uri = Uri.parse("https://api.whatsapp.com/send?phone=$cleanPhone&text=$encodedMsg")
                context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    fun openEmailComposer(to: String, subject: String, body: String): Boolean {
        return try {
            val mailto = Uri.parse(
                "mailto:${Uri.encode(to)}?subject=${Uri.encode(subject)}&body=${Uri.encode(body)}"
            )
            val intent = Intent(Intent.ACTION_SENDTO, mailto).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(Intent.createChooser(intent, "Send Email").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun placeCallOrDial(target: String): String {
        val digits = target.replace(Regex("""[^0-9+]"""), "")
        val resolvedNumber = if (digits.length >= 6) digits else lookupContactPhone(target)
        if (resolvedNumber.isNullOrBlank()) {
            return "Could not find phone number for \"$target\". Grant Contacts permission in Setup Wizard or speak the number."
        }
        val canCallDirect = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        val action = if (canCallDirect) Intent.ACTION_CALL else Intent.ACTION_DIAL
        return try {
            context.startActivity(Intent(action, Uri.parse("tel:$resolvedNumber")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            if (canCallDirect) "Calling $target ($resolvedNumber)." else "Opened dialer for $target ($resolvedNumber)."
        } catch (e: Exception) {
            "Could not start call: ${e.message}"
        }
    }

    private fun setFlashlight(enable: Boolean): String {
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val camId = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
                ?: return "No camera flash hardware found."
            cm.setTorchMode(camId, enable)
            if (enable) "Flashlight turned ON." else "Flashlight turned OFF."
        } catch (e: Exception) {
            "Could not toggle flashlight: ${e.message}"
        }
    }

    @Suppress("DEPRECATION")
    private fun handleWifi(enable: Boolean): String = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            context.startActivity(Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            "Opened quick Wi-Fi & Internet panel."
        } else {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            wm.isWifiEnabled = enable
            if (enable) "Wi-Fi turned ON." else "Wi-Fi turned OFF."
        }
    } catch (e: Exception) { "Could not open Wi-Fi settings: ${e.message}" }

    private fun handleVolume(lower: String): String {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        return when {
            lower.contains("mute") || lower.contains("silent") -> { am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, AudioManager.FLAG_SHOW_UI); "Media volume muted." }
            lower.contains("max") || lower.contains("full") -> { am.setStreamVolume(AudioManager.STREAM_MUSIC, max, AudioManager.FLAG_SHOW_UI); "Media volume set to maximum." }
            lower.contains("up") || lower.contains("increase") || lower.contains("louder") -> { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI); "Increased volume." }
            lower.contains("down") || lower.contains("decrease") || lower.contains("lower") -> { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI); "Decreased volume." }
            else -> {
                val pct = Regex("""(\d{1,3})\s*%?""").find(lower)?.groupValues?.get(1)?.toIntOrNull()
                if (pct != null) {
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, ((pct.coerceIn(0, 100) / 100f) * max).toInt(), AudioManager.FLAG_SHOW_UI)
                    "Volume set to ${pct.coerceIn(0, 100)}%."
                } else "Current media volume is ${(am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100) / max.coerceAtLeast(1)}%."
            }
        }
    }

    private fun readBatteryStatus(): String {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
        return "Battery is at $pct%${if (charging) " and charging." else "."}"
    }

    private fun readStorageStatus(): String {
        val stat = StatFs(Environment.getDataDirectory().path)
        val availGb = (stat.availableBlocksLong * stat.blockSizeLong) / (1024.0 * 1024.0 * 1024.0)
        val totalGb = (stat.blockCountLong * stat.blockSizeLong) / (1024.0 * 1024.0 * 1024.0)
        return String.format(Locale.US, "Internal storage: %.2f GB free out of %.2f GB total.", availGb, totalGb)
    }

    private fun setTimer(seconds: Int, label: String): String = try {
        context.startActivity(Intent(AlarmClock.ACTION_SET_TIMER).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            putExtra(AlarmClock.EXTRA_MESSAGE, "Nova Timer ($label)"); putExtra(AlarmClock.EXTRA_SKIP_UI, false)
        })
        "Setting timer for $label."
    } catch (e: Exception) { "Could not set timer: ${e.message}" }

    private fun setAlarm(hour: Int, minute: Int): String = try {
        context.startActivity(Intent(AlarmClock.ACTION_SET_ALARM).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute); putExtra(AlarmClock.EXTRA_MESSAGE, "Nova Alarm")
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
        })
        String.format(Locale.US, "Setting alarm for %02d:%02d.", hour, minute)
    } catch (e: Exception) { "Could not set alarm: ${e.message}" }

    private fun launchAppByName(name: String): String? {
        val pm = context.packageManager
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN, null).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        val target = name.lowercase(Locale.ROOT).trim()
        val match = apps.firstOrNull { val l = it.loadLabel(pm).toString().lowercase(Locale.ROOT); l == target || l.contains(target) } ?: return null
        val launchIntent = pm.getLaunchIntentForPackage(match.activityInfo.packageName)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) ?: return null
        return try { context.startActivity(launchIntent); "Opening ${match.loadLabel(pm)}." } catch (e: Exception) { "Could not open ${match.loadLabel(pm)}: ${e.message}" }
    }
}
