package com.novamobile.app.voice

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.novamobile.app.data.PrefsManager

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED ||
            intent.action == Intent.ACTION_LOCKED_BOOT_COMPLETED
        ) {
            try {
                if (PrefsManager(context).wakeWordServiceEnabled) {
                    NovaWakeWordService.start(context)
                }
            } catch (_: Exception) {}
        }
    }
}
