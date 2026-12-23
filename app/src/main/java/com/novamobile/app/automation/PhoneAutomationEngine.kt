package com.novamobile.app.automation

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.AlarmClock
import android.provider.Settings
import com.novamobile.app.data.NovaDatabaseHelper
import java.util.Locale

/**
 * Instant offline voice command handler for phone utilities & SQLite notes.
 * Returns null if the query should be answered by the AI model instead.
 */
class PhoneAutomationEngine(
    private val context: Context,
    private val db: NovaDatabaseHelper
) {

    fun tryHandleCommand(rawQuery: String): String? {
        val q = rawQuery.trim()
        val lower = q.lowercase(Locale.ROOT)

        // 1. Flashlight / Torch
        if (lower.contains("flashlight") || lower.contains("torch")) {
            val turnOn = lower.contains("on") || lower.contains("jalao") || lower.contains("chalu")
            val turnOff = lower.contains("off") || lower.contains("band")
            if (turnOn || turnOff) {
                return setFlashlight(turnOn)
            }
        }

        // 2. Wi-Fi toggle / panel
        if (lower.contains("wifi") || lower.contains("wi-fi")) {
            if (lower.contains("on") || lower.contains("off") || lower.contains("toggle") || lower.contains("open")) {
                return handleWifi(lower.contains("on"))
            }
        }

        // 3. Volume controls
        if (lower.contains("volume")) {
            return handleVolume(lower)
        }

        // 4. Battery & Storage status
        if (lower.contains("battery")) {
            return readBatteryStatus()
        }
        if (lower.contains("storage") || lower.contains("free space")) {
            return readStorageStatus()
        }

        // 5. Timer
        val timerMatch = Regex("""(?:set\s+)?timer\s+(?:for\s+)?(\d+)\s*(second|sec|minute|min|hour|hr)""").find(lower)
        if (timerMatch != null) {
            val amount = timerMatch.groupValues[1].toIntOrNull() ?: 1
            val unit = timerMatch.groupValues[2]
            val seconds = when {
                unit.startsWith("hr") || unit.startsWith("hour") -> amount * 3600
                unit.startsWith("min") -> amount * 60
                else -> amount
            }
            return setTimer(seconds, "$amount $unit")
        }

        // 6. Alarm
        val alarmMatch = Regex("""(?:set\s+)?alarm\s+(?:for|at)\s+(\d{1,2})(?::(\d{2}))?\s*(am|pm)?""").find(lower)
        if (alarmMatch != null) {
            var hour = alarmMatch.groupValues[1].toIntOrNull() ?: 7
            val minute = alarmMatch.groupValues[2].toIntOrNull() ?: 0
            val ampm = alarmMatch.groupValues[3]
            if (ampm == "pm" && hour in 1..11) hour += 12
            if (ampm == "am" && hour == 12) hour = 0
            return setAlarm(hour.coerceIn(0, 23), minute.coerceIn(0, 59))
        }

        // 7. Offline SQLite Notes
        if (lower.startsWith("remember ") || lower.startsWith("save note ") || lower.startsWith("take a note ") || lower.startsWith("note ")) {
            val noteBody = q.replaceFirst(Regex("""(?i)^(remember\s+to|remember|save\s+note|take\s+a\s+note|note)\s*"""), "").trim()
            if (noteBody.isNotBlank()) {
                db.addNote(noteBody)
                return "Saved offline note: \"$noteBody\""
            }
        }
        if (lower.contains("show my notes") || lower.contains("read my notes") || lower == "notes" || lower == "my notes") {
            val notes = db.getAllNotes()
            if (notes.isEmpty()) return "You don't have any offline notes saved yet."
            return "Your saved notes:\n" + notes.take(10).mapIndexed { i, n -> "${i + 1}. ${n.text}" }.joinToString("\n")
        }
        if (lower.contains("clear my notes") || lower.contains("delete all notes")) {
            val count = db.clearAllNotes()
            return "Cleared $count saved notes."
        }

        // 8. Global Accessibility navigation
        if (lower == "go home" || lower == "home screen") {
            val ok = NovaAccessibilityService.instance?.goHome() == true
            return if (ok) "Going to Home screen." else "Enable Nova Accessibility Service in Setup Wizard to navigate hands-free."
        }
        if (lower == "go back") {
            val ok = NovaAccessibilityService.instance?.goBack() == true
            return if (ok) "Navigated back." else "Enable Nova Accessibility Service in Setup Wizard for Go Back."
        }

        // 9. Open Installed App (e.g., "open whatsapp", "launch youtube", "open calculator")
        val openAppMatch = Regex("""^(?:open|launch|start)\s+([a-zA-Z0-9\s.+_-]{2,30})$""").find(lower)
        if (openAppMatch != null) {
            val targetName = openAppMatch.groupValues[1].trim()
            if (targetName != "nova" && !targetName.startsWith("nova ")) {
                val launchRes = launchAppByName(targetName)
                if (launchRes != null) return launchRes
            }
        }

        return null
    }

    private fun setFlashlight(enable: Boolean): String {
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return "No camera flash hardware found on this device."
            cm.setTorchMode(cameraId, enable)
            if (enable) "Flashlight turned ON." else "Flashlight turned OFF."
        } catch (e: Exception) {
            "Could not toggle flashlight: ${e.message}"
        }
    }

    @Suppress("DEPRECATION")
    private fun handleWifi(enable: Boolean): String {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val intent = Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                "Opened quick Wi-Fi & Internet panel."
            } else {
                val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                wm.isWifiEnabled = enable
                if (enable) "Wi-Fi turned ON." else "Wi-Fi turned OFF."
            }
        } catch (e: Exception) {
            "Could not open Wi-Fi settings: ${e.message}"
        }
    }

    private fun handleVolume(lower: String): String {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        return when {
            lower.contains("mute") || lower.contains("silent") -> {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, AudioManager.FLAG_SHOW_UI)
                "Media volume muted."
            }
            lower.contains("max") || lower.contains("full") -> {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, max, AudioManager.FLAG_SHOW_UI)
                "Media volume set to maximum."
            }
            lower.contains("up") || lower.contains("increase") || lower.contains("louder") -> {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                "Increased volume."
            }
            lower.contains("down") || lower.contains("decrease") || lower.contains("lower") -> {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                "Decreased volume."
            }
            else -> {
                val pctMatch = Regex("""(\d{1,3})\s*%?""").find(lower)
                val pct = pctMatch?.groupValues?.get(1)?.toIntOrNull()
                if (pct != null) {
                    val target = ((pct.coerceIn(0, 100) / 100f) * max).toInt()
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, target, AudioManager.FLAG_SHOW_UI)
                    "Volume set to ${pct.coerceIn(0, 100)}%."
                } else {
                    val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
                    "Current media volume is ${(cur * 100) / max.coerceAtLeast(1)}%."
                }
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

    private fun setTimer(seconds: Int, label: String): String {
        return try {
            val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                putExtra(AlarmClock.EXTRA_MESSAGE, "Nova Timer ($label)")
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            }
            context.startActivity(intent)
            "Setting timer for $label."
        } catch (e: Exception) {
            "Could not set timer: ${e.message}"
        }
    }

    private fun setAlarm(hour: Int, minute: Int): String {
        return try {
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, minute)
                putExtra(AlarmClock.EXTRA_MESSAGE, "Nova Alarm")
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            }
            context.startActivity(intent)
            String.format(Locale.US, "Setting alarm for %02d:%02d.", hour, minute)
        } catch (e: Exception) {
            "Could not set alarm: ${e.message}"
        }
    }

    private fun launchAppByName(name: String): String? {
        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN, null).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(mainIntent, 0)
        val normalizedTarget = name.lowercase(Locale.ROOT).trim()

        val match = apps.firstOrNull { ri ->
            val label = ri.loadLabel(pm).toString().lowercase(Locale.ROOT)
            label == normalizedTarget || label.contains(normalizedTarget)
        } ?: return null

        val pkg = match.activityInfo.packageName
        val launchIntent = pm.getLaunchIntentForPackage(pkg)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } ?: return null

        return try {
            context.startActivity(launchIntent)
            "Opening ${match.loadLabel(pm)}."
        } catch (e: Exception) {
            "Could not open ${match.loadLabel(pm)}: ${e.message}"
        }
    }
}
