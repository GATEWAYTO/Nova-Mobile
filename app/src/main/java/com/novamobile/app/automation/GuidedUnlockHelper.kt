package com.novamobile.app.automation

import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager
import kotlinx.coroutines.delay

/**
 * Wakes a sleeping screen and handles the "Unlock phone" voice command.
 * Uses the user's Android Keystore-encrypted PIN if saved and Accessibility keypad nodes
 * are exposed; otherwise guides the user safely through Android's native unlock prompt.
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

    suspend fun executeVoiceUnlock(
        context: Context,
        encryptedPin: String?,
        service: NovaAccessibilityService?
    ): String {
        wakeScreenBriefly(context, 12_000L)
        if (!isDeviceLocked(context)) {
            return "Your phone is already unlocked and ready. What should I do?"
        }

        if (!encryptedPin.isNullOrBlank() && service != null) {
            delay(450L)
            val attempted = service.attemptPinUnlock(encryptedPin)
            delay(700L)
            if (attempted && !isDeviceLocked(context)) {
                return "Phone unlocked. What would you like me to open?"
            }
            return "Screen is awake. Your phone's lockscreen security prevented automatic keypad entry — Step 1: Swipe up, Step 2: Enter your PIN or use fingerprint/face unlock."
        }

        return if (encryptedPin.isNullOrBlank()) {
            "Screen is awake now. Step 1: Swipe up on your lock screen. Step 2: Enter your PIN or use fingerprint/face unlock. (You can also save an encrypted PIN in Settings → Unlock Assistant.)"
        } else {
            "Screen is awake now. Turn on Nova Assistive Hands-Free in Accessibility settings or swipe up and enter your PIN/biometric to unlock."
        }
    }
}
