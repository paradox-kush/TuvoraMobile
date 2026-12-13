package com.nuvio.app.features.recordings.internal

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

/** Who is handing a schedule to [RecordingService]. */
internal enum class RecordingStartOrigin {
    /** An alarm fired while the app may be in the background (the exact-alarm FGS exemption applies). */
    ALARM,
    /** App start from MainActivity.onCreate: an Activity is visible, so a plain start is allowed. */
    VISIBLE_APP,
}

/**
 * How the recording service is started (B286). startForegroundService obliges the service to reach
 * startForeground within seconds or Android kills the whole app (ForegroundServiceDidNotStartInTimeException)
 * — and stopping it before then crashes too. A slow cold start (budget phone, main thread busy composing)
 * missed that window at every launch, and the overdue recording that triggered it stayed overdue, so the
 * app crash-looped. Only the background alarm path needs the foreground start; the visible app uses a
 * plain start, and the service still promotes itself to the foreground first thing.
 */
internal object RecordingServiceLaunch {
    /**
     * A foreground start only from the background alarm path, and only when the build may run foreground services:
     * store builds strip FOREGROUND_SERVICE, so startForeground() would throw and startForegroundService() would
     * then kill the app at its timeout (the TUVORA-ANDROID-PHONE-2 class). There a background recording cannot be
     * held in the foreground; the plain start below is attempted and a refusal is dropped, never a crash.
     */
    fun needsForegroundStart(origin: RecordingStartOrigin, foregroundServicesAllowed: Boolean = true): Boolean =
        origin == RecordingStartOrigin.ALARM && foregroundServicesAllowed

    fun start(context: Context, intent: Intent, origin: RecordingStartOrigin) {
        val allowed = com.nuvio.app.features.assistant.connection.internal.ForegroundServicePermission.granted(context)
        if (needsForegroundStart(origin, allowed)) {
            ContextCompat.startForegroundService(context, intent)
        } else {
            // Background start may be refused (IllegalStateException) on store builds; no contract, so no crash.
            runCatching { context.startService(intent) }
        }
    }
}
