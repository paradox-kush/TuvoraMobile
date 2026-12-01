package com.nuvio.app.core.sync

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The one periodic sync loop: at most one is ever running, it belongs to one profile, and it runs only
 * between [start] (app in front) and [stop] (app backgrounded, signed out, disposed). Starting it again
 * for the same profile is a no-op, so repeated foreground events and recompositions cannot stack loops
 * (the recurring-network rule's "lifecycle-bound, never duplicated").
 *
 * The schedule keeps its phase across a stop/start for the same profile: the next tick stays due at the
 * previous tick + [intervalMs]. Without that, a Desktop user switching windows more often than the
 * interval would restart the wait on every focus gain and never get a tick at all. A tick that fell due
 * while the loop was stopped runs [overdueDelayMs] after the restart: later than the foreground pull, so
 * on a resume it finds that pull recent and makes no request of its own. A first start, or another
 * profile, waits a full interval (the event that started it already pulled).
 */
internal class PeriodicSyncLoop(
    private val intervalMs: Long,
    private val overdueDelayMs: Long = intervalMs,
    private val nowMs: () -> Long,
    private val onTick: suspend (profileId: Int) -> Unit,
) {
    private val lock = SynchronizedObject()
    private var job: Job? = null
    private var profileId: Int? = null
    private var scheduleProfileId: Int? = null
    private var nextDueAtMs: Long? = null

    val isRunning: Boolean
        get() = synchronized(lock) { job?.isActive == true }

    /** Starts the loop for [profileId]; true when a new loop was started (false = already running for it). */
    fun start(scope: CoroutineScope, profileId: Int): Boolean {
        // The lock's synchronized() has no callsInPlace contract, so `previous` is the block's value
        // rather than a val assigned inside it.
        val previous: Job? = synchronized(lock) {
            if (job?.isActive == true && this.profileId == profileId) return false
            val replaced = job
            this.profileId = profileId
            val now = nowMs()
            val due = nextDueAtMs.takeIf { scheduleProfileId == profileId }
            val firstDelay = when {
                due == null -> intervalMs
                due > now -> due - now
                else -> minOf(overdueDelayMs, intervalMs)
            }
            scheduleProfileId = profileId
            nextDueAtMs = now + firstDelay
            job = scope.launch {
                var wait = firstDelay
                while (isActive) {
                    delay(wait)
                    synchronized(lock) { nextDueAtMs = nowMs() + intervalMs }
                    onTick(profileId)
                    wait = intervalMs
                }
            }
            replaced
        }
        previous?.cancel()
        return true
    }

    /** Stops the loop; the schedule's phase is kept for the next [start] of the same profile. */
    fun stop() {
        val running = synchronized(lock) {
            job.also {
                job = null
                profileId = null
            }
        }
        running?.cancel()
    }
}
