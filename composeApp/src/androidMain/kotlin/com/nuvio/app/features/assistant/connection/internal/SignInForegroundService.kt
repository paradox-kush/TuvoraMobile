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
import kotlinx.coroutines.CompletableDeferred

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

    /**
     * Foreground at the first callback, before anything can stop the service: a service started with
     * startForegroundService() that is stopped before startForeground() kills the app
     * (ForegroundServiceDidNotStartInTimeException; phone 1.28.0). A stop that arrived meanwhile is carried out here.
     */
    override fun onCreate() {
        super.onCreate()
        com.nuvio.app.AppExitReporter.recordStartKind(this, com.nuvio.app.StartKind.SIGN_IN_SERVICE)
        goForeground()
        if (SignInServiceGate.onForeground()) stopSelf()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Every startForegroundService() call must be answered with startForeground(), not only the first.
        goForeground()
        if (SignInServiceGate.onForeground()) stopSelf()
        return START_NOT_STICKY // a shortService cannot be sticky
    }

    override fun onDestroy() {
        SignInServiceGate.onDestroyed()
        super.onDestroy()
    }

    /**
     * True when the service is now foreground. The service is started with a plain startService() (see
     * [ShortServiceKeepAlive]), so a refusal here creates no startForegroundService() contract: the service simply
     * keeps the process as an ordinary started service until the listener stops it.
     */
    private fun goForeground(): Boolean {
        return try {
            val notification = buildNotification()
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (_: Exception) {
            // Not allowed now (no FOREGROUND_SERVICE permission, or the app already left the foreground).
            false
        }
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

/**
 * Whether the sign-in service may be stopped from outside yet. A stop that arrives before the service went foreground
 * is left to the service (it goes foreground, then stops itself), so stopService() never meets a service that has not
 * called startForeground().
 */
internal object SignInServiceGate {
    /** Completed once the service is foreground, or when there is nothing to wait for (refused, destroyed). */
    @Volatile
    private var started = CompletableDeferred<Unit>().apply { complete(Unit) }
    private var requested = false
    private var foreground = false
    private var stopPending = false

    @Synchronized
    fun onStartRequested() {
        requested = true
        stopPending = false
        if (!foreground) started = CompletableDeferred()
    }

    /** Suspends until the service went foreground (or the start was refused / the service ended). */
    suspend fun awaitForeground() = started.await()

    /** startForegroundService() itself was refused: nothing will start. */
    @Synchronized
    fun onStartRefused() = reset()

    /** True: stop the service now. False: nothing to stop, or the service stops itself once foreground. */
    @Synchronized
    fun onStopRequested(): Boolean {
        if (!requested) return false
        if (foreground) {
            reset()
            return true
        }
        stopPending = true
        return false
    }

    /** The service answered startForegroundService(). True: a stop came early; the service stops itself now. */
    @Synchronized
    fun onForeground(): Boolean {
        foreground = true
        started.complete(Unit)
        val stop = stopPending
        if (stop) reset()
        return stop
    }

    @Synchronized
    fun onDestroyed() = reset()

    private fun reset() {
        started.complete(Unit)
        requested = false
        foreground = false
        stopPending = false
    }
}

/** Starts and stops [SignInForegroundService]. A refusal (app not in an allowed state) never fails the sign-in. */
internal class ShortServiceKeepAlive(private val context: Context) : SignInKeepAlive {
    override fun start() {
        // Store (Play) builds remove FOREGROUND_SERVICE: startForeground() then always throws. Started with
        // startForegroundService(), that left a service that never went foreground and Android killed the app 30 s
        // later (TUVORA-ANDROID-PHONE-2, every Play sign-in). Without the permission there is no keep-alive at all.
        if (!ForegroundServicePermission.granted(context)) return
        SignInServiceGate.onStartRequested()
        try {
            // A plain start: sign-in begins from a visible Activity (an allowed state), and unlike
            // startForegroundService() it creates no "must call startForeground within the timeout" contract, so a
            // refused startForeground() in onCreate can never crash the app. The service still goes foreground
            // first thing; the flow waits for that (ready()) before the browser opens.
            context.startService(Intent(context, SignInForegroundService::class.java))
        } catch (_: Exception) {
            SignInServiceGate.onStartRefused()
            // Best effort: without the service the sign-in still works while the process lives.
        }
    }

    override suspend fun awaitStarted() = SignInServiceGate.awaitForeground()

    override fun stop() {
        if (!SignInServiceGate.onStopRequested()) return
        try {
            context.stopService(Intent(context, SignInForegroundService::class.java))
        } catch (_: Exception) {
        }
    }
}

/**
 * Whether this build may run foreground services at all. FOREGROUND_SERVICE is a normal (install-time) permission,
 * so it is granted exactly when the merged manifest declares it; store builds strip it (androidApp/src/playstore).
 */
internal object ForegroundServicePermission {
    fun granted(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, android.Manifest.permission.FOREGROUND_SERVICE) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
}
