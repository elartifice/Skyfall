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
import androidx.core.content.ContextCompat
import dev.skyfall.R
import dev.skyfall.SkyfallApp

/**
 * Android 14+ only grants the microphone to a background app while a
 * microphone foreground service is running, and that service can be started
 * only while an activity of ours is visible (the accessibility service is not
 * one of the while-in-use exemptions). Callers start this from the resumed
 * activity, then keep it up for the listening session.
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
        return try {
            startInForeground()
            SkyfallApp.from(this).runtime.onMicServiceReady()
            START_NOT_STICKY
        } catch (error: Throwable) {
            Log.e(TAG, "microphone foreground service rejected", error)
            SkyfallApp.from(this).runtime.onMicServiceFailed()
            stopSelf()
            START_NOT_STICKY
        }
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
            val intent = Intent(context, ListeningService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, ListeningService::class.java).setAction(ACTION_STOP))
        }
    }
}
