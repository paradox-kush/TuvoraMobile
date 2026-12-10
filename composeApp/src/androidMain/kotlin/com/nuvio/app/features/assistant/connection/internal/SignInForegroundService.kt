package com.nuvio.app.features.assistant.connection.internal

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * Holds the process while the person is in the browser signing in to ChatGPT, so the loopback socket survives
 * (Android may otherwise end a background process mid sign-in). Type `shortService`: for work that must finish
 * quickly and has no better type; it needs only `FOREGROUND_SERVICE`, no type-specific permission, times out after
 * about 3 minutes (the phone's sign-in wait, DR-53), calls `onTimeout`, and cannot start another foreground service
 * (developer.android.com/develop/background-work/services/fgs/service-types, "Short service"). It is started from
 * the app while its activity is visible (an exempt state, ../fgs/restrictions-bg-start) and stopped as soon as the
 * listener closes.
 *
 * The notification text is a placeholder the owner can reword: it is not part of `AssistantCopy`.
 */
class SignInForegroundService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (_: Exception) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        return START_NOT_STICKY // a shortService cannot be sticky
    }

    /** Android 14: the system asks the service to stop; it must do so promptly. */
    override fun onTimeout(startId: Int) { stopSelf(startId) }

    /** Android 15 adds the type to the callback. */
    override fun onTimeout(startId: Int, fgsType: Int) { stopSelf(startId) }

    private fun buildNotification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_LOW))
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(applicationInfo.icon)
            .setContentTitle(TITLE)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private companion object {
        const val NOTIFICATION_ID = 7411
        const val CHANNEL_ID = "assistant_sign_in"
        const val CHANNEL_NAME = "Connecting to ChatGPT"
        const val TITLE = "Connecting to ChatGPT"
    }
}

/** Starts and stops [SignInForegroundService]. A refusal (app not in an exempt state) never fails the sign-in. */
internal class ShortServiceKeepAlive(private val context: Context) : SignInKeepAlive {
    override fun start() {
        try {
            ContextCompat.startForegroundService(context, Intent(context, SignInForegroundService::class.java))
        } catch (_: Exception) {
            // Best effort: without the service the sign-in still works while the process lives.
        }
    }

    override fun stop() {
        try {
            context.stopService(Intent(context, SignInForegroundService::class.java))
        } catch (_: Exception) {
        }
    }
}
