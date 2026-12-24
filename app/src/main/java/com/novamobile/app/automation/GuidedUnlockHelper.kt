package com.novamobile.app.automation

import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager

/**
 * Helper to wake a sleeping screen and guide the user step-by-step through unlocking
 * their phone safely without bypassing Android OS lockscreen security.
 */
object GuidedUnlockHelper {

    fun wakeScreenBriefly(context: Context, durationMs: Long = 10_000L) {
        try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            @Suppress("DEPRECATION")
            val wl = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
                "NovaMobile:WakeScreen"
            )
            wl.acquire(durationMs.coerceIn(2_000L, 15_000L))
        } catch (_: Exception) {}
    }

    fun isDeviceLocked(context: Context): Boolean {
        return try {
            val km = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
            km.isKeyguardLocked
        } catch (_: Exception) {
            false
        }
    }

    fun buildGuidedUnlockReply(context: Context): String {
        wakeScreenBriefly(context)
        return if (isDeviceLocked(context)) {
            "Screen is awake now. Step 1: Swipe up on your lock screen. Step 2: Enter your PIN, password, or use fingerprint/face unlock (Android blocks apps from typing your lockscreen password automatically for security). Tell me what you'd like to open once it's unlocked."
        } else {
            "Your phone is already unlocked and ready. What should I do?"
        }
    }
}
