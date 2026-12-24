package com.novamobile.app.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.novamobile.app.MainActivity
import com.novamobile.app.NovaApplication
import com.novamobile.app.R
import com.novamobile.app.automation.GuidedUnlockHelper
import com.novamobile.app.data.ChatMessage
import com.novamobile.app.data.PrefsManager
import com.novamobile.app.overlay.FloatingVoiceOverlay
import com.novamobile.app.ui.NovaOrbView
import com.novamobile.app.visual.ScreenExplainDetector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class NovaWakeWordService : LifecycleService() {

    companion object {
        const val ACTION_START = "com.novamobile.app.action.START_WAKE"
        const val ACTION_STOP = "com.novamobile.app.action.STOP_WAKE"
        const val ACTION_WAKE_TRIGGERED = "com.novamobile.app.broadcast.OPEN_NOVA_TRIGGERED"
        const val EXTRA_COMMAND = "extra_command"
        private const val CHANNEL_ID = "nova_wake_channel"
        private const val NOTIF_ID = 4201

        @Volatile var isRunning: Boolean = false
            private set
        @Volatile var isMainUiForeground: Boolean = false

        fun start(context: Context) {
            val intent = Intent(context.applicationContext, NovaWakeWordService::class.java)
                .setAction(ACTION_START)
            ContextCompat.startForegroundService(context.applicationContext, intent)
        }
    }

    private lateinit var voskEngine: VoskWakeWordEngine
    private lateinit var voskDownloader: VoskModelDownloader
    private lateinit var overlay: FloatingVoiceOverlay
    private lateinit var prefs: PrefsManager
    private var wakeLock: PowerManager.WakeLock? = null

    private fun acquireWakeLock() {
        try {
            if (wakeLock?.isHeld == true) return
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NovaMobile:WakeWordMic").apply {
                setReferenceCounted(false)
                acquire(60 * 60 * 1000L)
            }
        } catch (_: Exception) {}
    }

    private fun releaseWakeLock() {
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
        wakeLock = null
    }

    override fun onCreate() {
        super.onCreate()
        acquireWakeLock()
        voskEngine = VoskWakeWordEngine(this)
        voskDownloader = VoskModelDownloader(this)
        overlay = FloatingVoiceOverlay(this)
        prefs = PrefsManager(this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) {
            prefs.wakeWordServiceEnabled = false
            stopSelf()
            return START_NOT_STICKY
        }
        acquireWakeLock()
        val notification = buildNotification("Listening for \"Wake Up\" or \"Uth Jao\"")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceCompat.startForeground(this, NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
        isRunning = true
        prefs.wakeWordServiceEnabled = true
        startWakeListening()
        return START_STICKY
    }

    private fun startWakeListening() {
        val modelDir = voskDownloader.findInstalledModelDir()
        if (modelDir == null) {
            updateNotification("Install offline Vosk model in Setup Wizard to enable Wake Up / Uth Jao")
            return
        }
        val app = application as NovaApplication
        voskEngine.start(lifecycleScope, modelDir, true, object : VoskWakeWordEngine.Listener {
            override fun onWakeWordDetected(inlineCommand: String) {
                GuidedUnlockHelper.wakeScreenBriefly(this@NovaWakeWordService, 10_000L)
                app.ttsManager.playWakeChime()
                if (isMainUiForeground) {
                    sendBroadcast(Intent(ACTION_WAKE_TRIGGERED).setPackage(packageName).putExtra(EXTRA_COMMAND, inlineCommand))
                } else {
                    overlay.updatePhotos(emptyList())
                    overlay.show("LISTENING...", "", NovaOrbView.OrbState.LISTENING)
                }
            }

            override fun onPartialCommand(partialText: String) {
                if (!isMainUiForeground) {
                    overlay.show("LISTENING...", partialText, NovaOrbView.OrbState.LISTENING)
                }
            }

            override fun onFinalCommand(commandText: String) {
                if (isMainUiForeground) {
                    sendBroadcast(Intent(ACTION_WAKE_TRIGGERED).setPackage(packageName).putExtra(EXTRA_COMMAND, commandText))
                } else {
                    handleBackgroundCommand(commandText)
                }
            }

            override fun onAudioAmplitude(level01: Float) {}
            override fun onEngineError(message: String) {
                updateNotification("Wake Up listener paused: $message")
            }
        })
    }

    private fun handleBackgroundCommand(commandText: String) {
        val app = application as NovaApplication
        if (!ScreenExplainDetector.isScreenQuery(commandText)) {
            overlay.updatePhotos(emptyList())
            overlay.show("AI THINKING...", "", NovaOrbView.OrbState.THINKING)
        }
        lifecycleScope.launch(Dispatchers.IO) {
            val history = app.dbHelper.getRecentMessages(10)
            app.dbHelper.insertMessage(ChatMessage(role = "user", content = commandText))
            val response = app.orchestrator.handleUserQuery(
                userQuery = commandText,
                history = history,
                onBeforeScreenshot = { overlay.hide() },
                onStatusUpdate = { status ->
                    overlay.show(status, "", NovaOrbView.OrbState.THINKING)
                },
                onPartialUpdate = { partial ->
                    overlay.show("ANSWERING...", partial, NovaOrbView.OrbState.SPEAKING)
                }
            )
            if (!response.isCorrupted) {
                app.dbHelper.insertMessage(
                    ChatMessage(
                        role = "assistant",
                        content = response.text,
                        sourceLabel = response.providerLabel,
                        photos = response.photos,
                        files = response.files
                    )
                )
            }
            overlay.show("NOVA", response.text, NovaOrbView.OrbState.SPEAKING)
            overlay.updatePhotos(response.photos)
            if (prefs.speakReplies || prefs.blindAccessibleMode) {
                app.ttsManager.speak(response.text)
            }
            val hideDelay = if (response.photos.isNotEmpty() || response.text.length > 140) 16000L else 11000L
            overlay.scheduleAutoHide(hideDelay)
        }
    }

    override fun onDestroy() {
        releaseWakeLock()
        isRunning = false
        voskEngine.stop()
        overlay.hide()
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.notif_channel_name), NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false); enableLights(false); enableVibration(false)
            }
        )
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stopIntent = PendingIntent.getService(this, 1, Intent(this, NovaWakeWordService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_nova_notif)
            .setContentTitle(getString(R.string.notif_listening_title))
            .setContentText(text).setOngoing(true).setSilent(true)
            .setContentIntent(openIntent).addAction(0, "Stop", stopIntent).build()
    }

    private fun updateNotification(text: String) {
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIF_ID, buildNotification(text))
    }
}
