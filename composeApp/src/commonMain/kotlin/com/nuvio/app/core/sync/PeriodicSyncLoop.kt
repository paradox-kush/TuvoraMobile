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
 * The first tick waits a full [intervalMs]: the foreground event that started the loop already ran its
 * own pull.
 */
internal class PeriodicSyncLoop(
    private val intervalMs: Long,
    private val onTick: suspend (profileId: Int) -> Unit,
) {
    private val lock = SynchronizedObject()
    private var job: Job? = null
    private var profileId: Int? = null

    val isRunning: Boolean
        get() = synchronized(lock) { job?.isActive == true }

    /** Starts the loop for [profileId]; true when a new loop was started (false = already running for it). */
    fun start(scope: CoroutineScope, profileId: Int): Boolean {
        val previous: Job?
        synchronized(lock) {
            if (job?.isActive == true && this.profileId == profileId) return false
            previous = job
            this.profileId = profileId
            job = scope.launch {
                while (isActive) {
                    delay(intervalMs)
                    onTick(profileId)
                }
            }
        }
        previous?.cancel()
        return true
    }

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
