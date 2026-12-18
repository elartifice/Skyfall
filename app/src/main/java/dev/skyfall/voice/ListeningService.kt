package dev.skyfall.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import dev.skyfall.R
import dev.skyfall.SkyfallApp

/**
 * Android 14+ only grants the microphone to a background app while a
 * microphone foreground service is running. Whether that service may start
 * with no activity of ours on screen is Android's decision at the moment of
 * [startForeground], so this service reports the answer both ways and the
 * runtime brings the activity forward only after a refusal.
 *
 * It is started with startService, not startForegroundService. The second
 * form turns a refused [startForeground] into a crash of the whole process,
 * and that process is also the accessibility service.
 *
 * This service does not open an AudioRecord. SpeechRecognizer is the only
 * capture; holding a second recorder here would starve it.
 */
class ListeningService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            startInForeground()
            SkyfallApp.from(this).runtime.onMicServiceReady()
        } catch (error: Throwable) {
            Log.w(TAG, "microphone foreground service refused", error)
            stopSelf()
            SkyfallApp.from(this).runtime.onMicServiceFailed()
        }
        // A listening session does not outlive the process, so there is nothing to restart.
        return START_NOT_STICKY
    }

    private fun startInForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Listening", NotificationManager.IMPORTANCE_LOW).apply {
                    setShowBadge(false)
                    description = getString(R.string.listening_notification)
                },
            )
        }
        val notification = Notification.Builder(this, CHANNEL)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.listening_notification))
            .setSmallIcon(R.drawable.ic_launcher)
            .setOngoing(true)
            .build()
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
        )
    }

    companion object {
        private const val TAG = "Skyfall"
        const val ACTION_STOP = "dev.skyfall.STOP_LISTENING"
        private const val CHANNEL = "skyfall-mic"
        private const val NOTIFICATION_ID = 42

        fun start(context: Context) {
            context.startService(Intent(context, ListeningService::class.java))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, ListeningService::class.java).setAction(ACTION_STOP))
        }
    }
}
