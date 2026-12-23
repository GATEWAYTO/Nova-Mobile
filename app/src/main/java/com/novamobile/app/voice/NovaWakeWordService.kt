package com.novamobile.app.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.novamobile.app.MainActivity
import com.novamobile.app.NovaApplication
import com.novamobile.app.R
import com.novamobile.app.data.ChatMessage
import com.novamobile.app.data.PrefsManager
import com.novamobile.app.overlay.FloatingVoiceOverlay
import com.novamobile.app.ui.NovaOrbView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Lightweight background Foreground Service listening strictly for "OpenNova".
 * Wakes MainActivity if foregrounded, or displays the slim Floating Voice Overlay if backgrounded.
 */
class NovaWakeWordService : LifecycleService() {

    companion object {
        const val ACTION_START = "com.novamobile.app.action.START_WAKE"
        const val ACTION_STOP = "com.novamobile.app.action.STOP_WAKE"
        const val ACTION_WAKE_TRIGGERED = "com.novamobile.app.broadcast.OPEN_NOVA_TRIGGERED"
        const val EXTRA_COMMAND = "extra_command"
        private const val CHANNEL_ID = "nova_wake_channel"
        private const val NOTIF_ID = 4201

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var isMainUiForeground: Boolean = false
    }

    private lateinit var voskEngine: VoskWakeWordEngine
    private lateinit var voskDownloader: VoskModelDownloader
    private lateinit var overlay: FloatingVoiceOverlay
    private lateinit var prefs: PrefsManager

    override fun onCreate() {
        super.onCreate()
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

        val notification = buildNotification("Listening strictly for \"OpenNova\"")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceCompat.startForeground(
                this,
                NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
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
            updateNotification("Install offline Vosk model in Setup Wizard to enable OpenNova wake word")
            return
        }

        val app = application as NovaApplication
        voskEngine.start(
            scope = lifecycleScope,
            modelDir = modelDir,
            requireWakeWord = true,
            listener = object : VoskWakeWordEngine.Listener {
                override fun onWakeWordDetected(inlineCommand: String) {
                    app.ttsManager.playWakeChime()
                    if (isMainUiForeground) {
                        sendBroadcast(
                            Intent(ACTION_WAKE_TRIGGERED).setPackage(packageName).apply {
                                putExtra(EXTRA_COMMAND, inlineCommand)
                            }
                        )
                    } else {
                        overlay.show(
                            stateText = "OpenNova • Listening...",
                            queryText = inlineCommand,
                            orbState = NovaOrbView.OrbState.LISTENING
                        )
                    }
                }

                override fun onPartialCommand(partialText: String) {
                    if (!isMainUiForeground) {
                        overlay.show(
                            stateText = "OpenNova • Listening...",
                            queryText = partialText,
                            orbState = NovaOrbView.OrbState.LISTENING
                        )
                    }
                }

                override fun onFinalCommand(commandText: String) {
                    if (isMainUiForeground) {
                        sendBroadcast(
                            Intent(ACTION_WAKE_TRIGGERED).setPackage(packageName).apply {
                                putExtra(EXTRA_COMMAND, commandText)
                            }
                        )
                    } else {
                        handleBackgroundCommand(commandText)
                    }
                }

                override fun onAudioAmplitude(level01: Float) {}

                override fun onEngineError(message: String) {
                    updateNotification("OpenNova listener paused: $message")
                }
            }
        )
    }

    private fun handleBackgroundCommand(commandText: String) {
        val app = application as NovaApplication
        overlay.show(
            stateText = "OpenNova • Thinking...",
            queryText = commandText,
            orbState = NovaOrbView.OrbState.THINKING
        )

        lifecycleScope.launch(Dispatchers.IO) {
            val history = app.dbHelper.getRecentMessages(6)
            app.dbHelper.insertMessage(ChatMessage(role = "user", content = commandText))

            val response = app.orchestrator.handleUserQuery(commandText, history) { partial ->
                overlay.show(
                    stateText = "OpenNova • Answering...",
                    queryText = commandText,
                    responseText = partial,
                    orbState = NovaOrbView.OrbState.SPEAKING
                )
            }

            if (!response.isCorrupted) {
                app.dbHelper.insertMessage(
                    ChatMessage(
                        role = "assistant",
                        content = response.text,
                        sourceLabel = response.providerLabel,
                        photos = response.photos
                    )
                )
            }

            overlay.show(
                stateText = "OpenNova • ${response.providerLabel}",
                queryText = commandText,
                responseText = response.text,
                orbState = NovaOrbView.OrbState.SPEAKING
            )
            overlay.updatePhotos(response.photos)

            if (prefs.speakReplies) {
                app.ttsManager.speak(response.text)
            }
            overlay.scheduleAutoHide(9000L)
        }
    }

    override fun onDestroy() {
        isRunning = false
        voskEngine.stop()
        overlay.hide()
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, NovaWakeWordService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_nova_notif)
            .setContentTitle(getString(R.string.notif_listening_title))
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openIntent)
            .addAction(0, "Stop", stopIntent)
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(text))
    }
}
