package com.novamobile.app.ui

import android.app.ActivityManager
import android.content.Context
import java.io.RandomAccessFile
import java.util.Locale

data class SystemStats(val appHeapUsedMb: Long, val availSystemRamMb: Long, val totalSystemRamMb: Long, val lowMemory: Boolean, val cpuPercent: Int) {
    fun formatCompact(): String = "RAM: ${availSystemRamMb}/${totalSystemRamMb} MB free (App ${appHeapUsedMb} MB)${if (lowMemory) " [LOW]" else ""} | CPU: $cpuPercent%"
}

class SystemMonitor(private val context: Context) {
    private var prevIdle = 0L; private var prevTotal = 0L

    fun readStats(): SystemStats {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo(); am.getMemoryInfo(mi)
        val rt = Runtime.getRuntime()
        val appUsedMb = (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)
        val availMb = mi.availMem / (1024L * 1024L)
        val totalMb = mi.totalMem / (1024L * 1024L)
        return SystemStats(appUsedMb, availMb, totalMb, mi.lowMemory || availMb < 220L, readCpuUsagePercent())
    }

    private fun readCpuUsagePercent(): Int {
        return try {
            RandomAccessFile("/proc/stat", "r").use { reader ->
                val parts = (reader.readLine() ?: return 0).trim().split(Regex("\\s+"))
                if (parts.size < 5) return 0
                val idle = parts[4].toLongOrNull() ?: 0L
                val total = (1..7).sumOf { parts.getOrNull(it)?.toLongOrNull() ?: 0L }
                val dt = total - prevTotal; val di = idle - prevIdle
                prevTotal = total; prevIdle = idle
                if (dt > 0L) (((dt - di) * 100L) / dt).toInt().coerceIn(0, 100) else 0
            }
        } catch (_: Exception) {
            val rt = Runtime.getRuntime()
            (((rt.totalMemory() - rt.freeMemory()) * 100L) / rt.maxMemory().coerceAtLeast(1L)).toInt().coerceIn(1, 99)
        }
    }

    fun formatRamLine(): String {
        val s = readStats()
        return String.format(Locale.US, "Device RAM: %d MB free / %d MB total • App Heap: %d MB", s.availSystemRamMb, s.totalSystemRamMb, s.appHeapUsedMb)
    }
}
