package com.nuvio.app.features.recordings.internal

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.nuvio.app.core.foreground.ForegroundServiceAvailability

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
     * A foreground start only from the background alarm path, and only when [RecordingService] may go foreground in
     * this build (declared, FOREGROUND_SERVICE and its type permission granted: dataSync on Play, mediaPlayback
     * elsewhere). Without that, startForeground() would throw and startForegroundService() would then kill the app at
     * its timeout (the TUVORA-ANDROID-PHONE-2 class); the plain start below is attempted instead and a refusal is
     * dropped, never a crash.
     */
    fun needsForegroundStart(origin: RecordingStartOrigin, foregroundServicesAllowed: Boolean = true): Boolean =
        origin == RecordingStartOrigin.ALARM && foregroundServicesAllowed

    /**
     * Throws what Android throws when it refuses the start from the background (IllegalStateException, including
     * ForegroundServiceStartNotAllowedException, or SecurityException) on the alarm path: the receiver turns that into
     * a FAILED row and a notification naming the programme.
     */
    fun start(context: Context, intent: Intent, origin: RecordingStartOrigin) {
        val allowed = ForegroundServiceAvailability.canRunInForeground(context, RecordingService::class.java)
        if (needsForegroundStart(origin, allowed)) {
            ContextCompat.startForegroundService(context, intent)
        } else if (origin == RecordingStartOrigin.ALARM) {
            // No startForegroundService contract, so a refusal cannot crash later; it is thrown to the receiver now.
            context.startService(intent)
        } else {
            // The visible app sweeping overdue schedules: a refusal is dropped (the service reports its own).
            runCatching { context.startService(intent) }
        }
    }
}
