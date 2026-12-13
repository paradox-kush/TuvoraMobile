package com.nuvio.app.features.recordings.internal

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.nuvio.app.features.recordings.api.FireResult
import com.nuvio.app.features.recordings.api.RecordingsAccess
import com.nuvio.app.features.recordings.api.RecordingsPort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * An alarm went off: hand the schedule id to the foreground service. An EXACT alarm may start a
 * foreground service from the background; an INEXACT one can be refused (Android 12+). A refusal is
 * never silent: the recording becomes a FAILED row saying Android refused it (with Retry) and a
 * notification names the programme.
 */
class RecordingAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val id = intent?.getStringExtra(AndroidRecordingAlarms.EXTRA_SCHEDULE_ID)?.takeIf { it.isNotBlank() } ?: return
        try {
            RecordingServiceLaunch.start(context, RecordingService.fireIntent(context, id), RecordingStartOrigin.ALARM)
        } catch (e: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException (API 31+) and the pre-31 background-start limit both land here.
            reportRefused(context, id, RecordingSystemStopPolicy.causeOfRefusal(e.message))
        } catch (e: SecurityException) {
            reportRefused(context, id, RecordingStopCause.FOREGROUND_REFUSED)
        }
    }

    private fun reportRefused(context: Context, id: String, cause: RecordingStopCause) {
        val port = RecordingsAccess.current() ?: return RecordingNotifications.couldNotStart(context)
        val app = context.applicationContext
        val pending = goAsync()
        scope.launch {
            try {
                markRefused(app, port, id, cause)
            } finally {
                pending.finish()
            }
        }
    }

    internal companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        /** Bounded well inside the broadcast's ~10 s: the row is marked, then the notification names the programme. */
        internal suspend fun markRefused(context: Context, port: RecordingsPort, id: String, cause: RecordingStopCause) {
            val result = withTimeoutOrNull(5_000L) {
                runCatching { port.stopForSystem(id, RecordingSystemStopPolicy.problemFor(cause)) }.getOrNull()
            }
            if (result == FireResult.NotFound || result == FireResult.AlreadyHandled) return
            val state = port.state.value
            val title = state.recordings.firstOrNull { it.scheduleId == id }?.title
                ?: state.schedules.firstOrNull { it.id == id }?.title
            RecordingNotifications.stoppedBySystem(context, id, RecordingSystemStopPolicy.notice(cause, title, result))
        }
    }
}
