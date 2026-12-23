package com.novamobile.app.ui

import android.app.ActivityManager
import android.content.Context
import java.io.RandomAccessFile
import java.util.Locale

data class SystemStats(
    val appHeapUsedMb: Long,
    val availSystemRamMb: Long,
    val totalSystemRamMb: Long,
    val lowMemory: Boolean,
    val cpuPercent: Int
) {
    fun formatCompact(): String {
        val warn = if (lowMemory) " [LOW]" else ""
        return "RAM: ${availSystemRamMb}/${totalSystemRamMb} MB free (App ${appHeapUsedMb} MB)$warn | CPU: $cpuPercent%"
    }
}

class SystemMonitor(private val context: Context) {

    private var prevIdle: Long = 0L
    private var prevTotal: Long = 0L

    fun readStats(): SystemStats {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)

        val rt = Runtime.getRuntime()
        val appUsedMb = (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)
        val availMb = mi.availMem / (1024L * 1024L)
        val totalMb = mi.totalMem / (1024L * 1024L)
        val cpuPct = readCpuUsagePercent()

        return SystemStats(
            appHeapUsedMb = appUsedMb,
            availSystemRamMb = availMb,
            totalSystemRamMb = totalMb,
            lowMemory = mi.lowMemory || availMb < 220L,
            cpuPercent = cpuPct
        )
    }

    private fun readCpuUsagePercent(): Int {
        return try {
            RandomAccessFile("/proc/stat", "r").use { reader ->
                val line = reader.readLine() ?: return 0
                val parts = line.trim().split(Regex("\\s+"))
                if (parts.size < 5) return 0
                val user = parts[1].toLongOrNull() ?: 0L
                val nice = parts[2].toLongOrNull() ?: 0L
                val system = parts[3].toLongOrNull() ?: 0L
                val idle = parts[4].toLongOrNull() ?: 0L
                val iowait = parts.getOrNull(5)?.toLongOrNull() ?: 0L
                val irq = parts.getOrNull(6)?.toLongOrNull() ?: 0L
                val softirq = parts.getOrNull(7)?.toLongOrNull() ?: 0L

                val total = user + nice + system + idle + iowait + irq + softirq
                val diffTotal = total - prevTotal
                val diffIdle = idle - prevIdle
                prevTotal = total
                prevIdle = idle

                if (diffTotal > 0L) {
                    (((diffTotal - diffIdle) * 100L) / diffTotal).toInt().coerceIn(0, 100)
                } else 0
            }
        } catch (_: Exception) {
            // Android 8+ SELinux may restrict /proc/stat; fallback to lightweight heap pressure estimate
            val rt = Runtime.getRuntime()
            val maxMem = rt.maxMemory().coerceAtLeast(1L)
            val used = rt.totalMemory() - rt.freeMemory()
            ((used * 100L) / maxMem).toInt().coerceIn(1, 99)
        }
    }

    fun formatRamLine(): String {
        val s = readStats()
        return String.format(
            Locale.US,
            "Device RAM: %d MB free / %d MB total • App Heap: %d MB",
            s.availSystemRamMb,
            s.totalSystemRamMb,
            s.appHeapUsedMb
        )
    }
}
