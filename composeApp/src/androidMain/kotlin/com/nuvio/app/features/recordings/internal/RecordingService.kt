package com.nuvio.app.features.recordings.internal

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import com.nuvio.app.core.foreground.ForegroundServiceAvailability
import com.nuvio.app.features.recordings.api.FireResult
import com.nuvio.app.features.recordings.api.RecordingStatus
import com.nuvio.app.features.recordings.api.RecordingsAccess
import com.nuvio.app.features.recordings.api.RecordingsPort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Keeps the process alive (foreground) while a recording runs. Its type comes from the merged manifest: mediaPlayback
 * in full builds (owner decision), dataSync in store builds (saving a stream to disk is data transfer; Play's
 * foreground-service declaration, support.google.com/googleplay/android-developer/answer/13392821). dataSync has a
 * time budget on Android 15+ (6 h per 24 h): Android then calls [onTimeout] and the service must stop within seconds.
 * The recording is never lost silently: what was written is kept, the row says why it stopped, and a notification
 * names the programme. The same goes for a start Android refuses ([RecordingStopCause]). Each fire runs the repository's `fire()` in a service-owned scope; the service stops itself
 * when none is left. START_NOT_STICKY: if the system kills it, the repository's startup recovery
 * (not a sticky restart) decides what to retry.
 */
open class RecordingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // Touched on the main thread only (onStartCommand and completion posts).
    private val active = HashMap<String, Job>()
    private var notifier: Job? = null
    private var lastStartId = 0
    private var timingOut = false
    /** Why the last [promote] was refused (null after a success). */
    private var refusal: RecordingStopCause? = null
    private val main by lazy { android.os.Handler(mainLooper) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        com.nuvio.app.AppExitReporter.recordStartKind(this, com.nuvio.app.StartKind.RECORDING_SERVICE)
        lastStartId = startId
        val id = intent?.getStringExtra(AndroidRecordingAlarms.EXTRA_SCHEDULE_ID)?.takeIf { it.isNotBlank() }
        val port = RecordingsAccess.current()
        if (id == null || port == null) {
            // startForegroundService() obliges us to call startForeground even to quit.
            promote(RecordingNotifications.ongoing(this, "Recording", "Nothing to record", null, null))
            finish()
            return START_NOT_STICKY
        }
        if (intent.action == ACTION_CANCEL) {
            scope.launch {
                port.cancel(id)
                // A stale Cancel (nothing running) must not leave a started service behind.
                android.os.Handler(mainLooper).post { if (active.isEmpty()) finish() }
            }
            return START_NOT_STICKY
        }
        // Always answered with startForeground first: a startForegroundService() left unanswered kills the app.
        val promoted = promote(RecordingNotifications.ongoing(this, "Recording", "Starting…", null, id))
        if (!promoted || timingOut) {
            // Android would not hold this recording in the foreground: say so on the row and in a notification, never
            // a silent no-show. (After the time budget ran out, a new start would be refused the same way.)
            val cause = if (timingOut) RecordingStopCause.TIME_LIMIT else refusal ?: RecordingStopCause.FOREGROUND_REFUSED
            stopForSystem(port, listOf(id), cause)
            return START_NOT_STICKY
        }
        if (active.containsKey(id)) return START_NOT_STICKY
        active[id] = scope.launch {
            val now = System.currentTimeMillis()
            port.start(now)
            port.fire(id, now)
        }.also { job ->
            job.invokeOnCompletion {
                android.os.Handler(mainLooper).post {
                    active.remove(id)
                    if (active.isEmpty()) finish()
                }
            }
        }
        startNotifier()
        return START_NOT_STICKY
    }

    /** Refreshes the ongoing notification from the repository: title, bytes so far, a percent against the estimate. */
    private fun startNotifier() {
        if (notifier?.isActive == true) return
        val port = RecordingsAccess.current() ?: return
        notifier = scope.launch {
            combine(port.state, port.progress) { state, progress -> state to progress }
                .sample(notificationIntervalMs)
                .collect { (state, progress) ->
                    val live = state.recordings.filter { it.status == RecordingStatus.RECORDING }
                    val first = live.firstOrNull() ?: return@collect
                    val bytes = progress[first.id] ?: first.sizeBytes
                    val estimate = RecordingSpacePolicy.estimateBytes(first.programmeEndMs - first.programmeStartMs)
                    val percent = if (estimate > 0) (bytes * 100 / estimate).toInt().coerceAtMost(99) else null
                    val title = if (live.size > 1) "Recording ${live.size} shows" else first.title
                    val text = "${bytes / (1024 * 1024)} MB saved"
                    first.scheduleId?.let { sid ->
                        refresh(RecordingNotifications.ongoing(this@RecordingService, title, text, percent, sid))
                    }
                }
        }
    }

    /**
     * Android 15+: the dataSync budget is spent. Every running capture is ended now (footage kept, rows marked
     * [RecordingStopCause.TIME_LIMIT]) and the service stops within [TIMEOUT_GRACE_MS], the few seconds Android allows
     * (developer.android.com/develop/background-work/services/fgs/timeout).
     */
    override fun onTimeout(startId: Int, fgsType: Int) = onTimeLimit()

    /** Android 14 calls this form (only for shortService, which this is not); handled the same in case an OEM does. */
    override fun onTimeout(startId: Int) = onTimeLimit()

    private fun onTimeLimit() {
        if (timingOut) return
        timingOut = true
        notifier?.cancel()
        val port = RecordingsAccess.current()
        if (port == null) {
            finishAll()
            return
        }
        stopForSystem(port, active.keys.toList(), RecordingStopCause.TIME_LIMIT)
    }

    /**
     * Tells the repository that Android ended (or refused) [ids], notifies per programme, then stops the service. Bounded:
     * the service stops after [TIMEOUT_GRACE_MS] even if the repository has not answered.
     */
    private fun stopForSystem(port: RecordingsPort, ids: List<String>, cause: RecordingStopCause) {
        // After a timeout nothing may keep running; after a refusal, only this start ends (others may be recording).
        val end = { if (cause == RecordingStopCause.TIME_LIMIT) finishAll() else if (active.isEmpty()) finish() }
        val backstop = Runnable { end() }
        main.postDelayed(backstop, TIMEOUT_GRACE_MS)
        val problem = RecordingSystemStopPolicy.problemFor(cause)
        scope.launch {
            val results = withTimeoutOrNull(TIMEOUT_GRACE_MS - NOTIFY_MARGIN_MS) {
                ids.map { id -> async { id to runCatching { port.stopForSystem(id, problem) }.getOrNull() } }.awaitAll()
            } ?: ids.map { it to null }
            val titles = results.associate { (id, _) -> id to titleOf(port, id) }
            main.post {
                for ((id, result) in results) {
                    if (result == FireResult.NotFound || result == FireResult.AlreadyHandled) continue
                    RecordingNotifications.stoppedBySystem(
                        this@RecordingService, id, RecordingSystemStopPolicy.notice(cause, titles[id], result),
                    )
                }
                main.removeCallbacks(backstop)
                end()
            }
        }
    }

    private fun titleOf(port: RecordingsPort, scheduleId: String): String? {
        val state = port.state.value
        return state.recordings.firstOrNull { it.scheduleId == scheduleId }?.title
            ?: state.schedules.firstOrNull { it.id == scheduleId }?.title
    }

    /** Stops whatever start ids are pending: after a timeout nothing of this service may keep running. */
    private fun finishAll() {
        notifier?.cancel()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /**
     * Enters the foreground ONCE per start command with its first notification. Re-calling
     * startForeground on every progress sample is a background-start policy risk on Android 14+
     * (and logs a warning each time); progress goes through [refresh] instead.
     * False when Android refuses to make us foreground (started from the background without an exemption, or a
     * spent time budget); the caller marks the recording and notifies.
     */
    private fun promote(notification: Notification): Boolean = try {
        enterForeground(notification)
        refusal = null
        true
    } catch (e: IllegalStateException) {
        // ForegroundServiceStartNotAllowedException (API 31+) is one: the caller reports it, naming the programme.
        refusal = RecordingSystemStopPolicy.causeOfRefusal(e.message)
        false
    } catch (e: SecurityException) {
        refusal = RecordingStopCause.FOREGROUND_REFUSED
        false
    }

    /** Seam: the single startForeground call (tests count it). */
    internal open fun enterForeground(notification: Notification) {
        ServiceCompat.startForeground(this, RecordingNotifications.ONGOING_ID, notification, foregroundType(this))
    }

    /** Seam: progress update of the SAME ongoing notification id, no startForeground. */
    internal open fun refresh(notification: Notification) {
        try {
            NotificationManagerCompat.from(this).notify(RecordingNotifications.ONGOING_ID, notification)
        } catch (_: SecurityException) {
            // POST_NOTIFICATIONS not granted: the foreground notification itself is unaffected.
        }
    }

    /** Seam: progress refresh cadence. */
    internal open val notificationIntervalMs: Long get() = NOTIFICATION_INTERVAL_MS

    private fun finish() {
        notifier?.cancel()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        // The latest start id: a newer start that arrived meanwhile keeps the service alive.
        stopSelf(lastStartId)
    }

    override fun onDestroy() {
        // Anything still running is cancelled by the system, not the user: the repository records each
        // as STALLED and re-arms it (only an explicit cancel() is CANCELLED_BY_USER).
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_FIRE = "com.nuvio.app.recordings.action.SERVICE_FIRE"
        const val ACTION_CANCEL = "com.nuvio.app.recordings.action.SERVICE_CANCEL"
        private const val NOTIFICATION_INTERVAL_MS = 2_000L

        /** How long a system stop may take before the service stops anyway (Android allows a few seconds after onTimeout). */
        internal const val TIMEOUT_GRACE_MS = 3_000L
        private const val NOTIFY_MARGIN_MS = 500L

        /**
         * The type passed to startForeground: exactly the one this build's manifest declares (dataSync in store builds,
         * mediaPlayback otherwise). A type the manifest does not declare throws on API 34+. When the service cannot be
         * resolved, FOREGROUND_SERVICE_TYPE_MANIFEST asks for the declared types.
         */
        internal fun foregroundType(context: Context): Int =
            ForegroundServiceAvailability.declaredType(context, RecordingService::class.java)?.takeIf { it != 0 }
                ?: ServiceInfo.FOREGROUND_SERVICE_TYPE_MANIFEST

        fun fireIntent(context: Context, scheduleId: String): Intent =
            Intent(context, RecordingService::class.java).setAction(ACTION_FIRE)
                .putExtra(AndroidRecordingAlarms.EXTRA_SCHEDULE_ID, scheduleId)

        fun cancelIntent(context: Context, scheduleId: String): Intent =
            Intent(context, RecordingService::class.java).setAction(ACTION_CANCEL)
                .putExtra(AndroidRecordingAlarms.EXTRA_SCHEDULE_ID, scheduleId)
    }
}
