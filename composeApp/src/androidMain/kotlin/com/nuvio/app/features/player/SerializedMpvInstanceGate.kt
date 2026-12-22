package com.nuvio.app.features.player

import java.util.concurrent.CompletableFuture

/**
 * Process-wide ownership gate for native MPV cores.
 *
 * A lease becomes ready only after the previous lease has completed destruction. This prevents
 * Compose from initializing a replacement core while the old core still owns sockets, pipes,
 * codecs, GPU fences, or Surface buffers.
 *
 * The wait has an end (12-22): a core whose decoder or demuxer thread never returns never finishes closing, and the
 * next film then failed for it. Its owner calls [Lease.abandon] once the close has taken [TEARDOWN_PATIENCE_MS]; the
 * successor starts beside it. [MAX_STUCK_CORES] bounds what stuck cores can hold: past it, [admitsNewCore] refuses.
 */
internal class SerializedMpvInstanceGate {
    private val lock = Any()
    private var nextId = 1L
    private var tail = CompletableFuture.completedFuture(Unit)
    private val initializedIds = mutableSetOf<Long>()
    private val stuckIds = mutableSetOf<Long>()
    private var registeredCount = 0
    private var peakInitializedCount = 0

    fun register(): Lease = synchronized(lock) {
        val predecessor = tail
        val completion = CompletableFuture<Unit>()
        val lease = Lease(nextId++, predecessor, completion)
        tail = completion
        registeredCount += 1
        lease
    }

    /** False while so many cores are stuck closing that one more would only add to the pile. */
    fun admitsNewCore(): Boolean = synchronized(lock) { stuckIds.size < MAX_STUCK_CORES }

    fun snapshot(): MpvInstanceGateSnapshot = synchronized(lock) {
        MpvInstanceGateSnapshot(
            initializedInstances = initializedIds.size,
            waitingInstances = (registeredCount - initializedIds.size).coerceAtLeast(0),
            peakInitializedInstances = peakInitializedCount,
            stuckInstances = stuckIds.size,
        )
    }

    inner class Lease internal constructor(
        val id: Long,
        private val predecessor: CompletableFuture<Unit>,
        private val completion: CompletableFuture<Unit>,
    ) {
        private var completed = false

        fun whenReady(action: () -> Unit) {
            predecessor.whenComplete { _, _ -> action() }
        }

        fun markInitialized() {
            synchronized(lock) {
                if (completed) return
                initializedIds += id
                peakInitializedCount = maxOf(peakInitializedCount, initializedIds.size)
            }
        }

        fun complete() {
            synchronized(lock) {
                if (completed) return
                completed = true
                stuckIds -= id
                initializedIds -= id
                registeredCount = (registeredCount - 1).coerceAtLeast(0)
                // Publish the released ownership state before unblocking the successor. A
                // synchronous whenReady callback must never observe both cores as active.
                completion.complete(Unit)
            }
        }

        /** The close is taking too long: let the successor start. The core still counts as alive until [complete]. */
        fun abandon() {
            synchronized(lock) {
                if (completed || !stuckIds.add(id)) return
                completion.complete(Unit)
            }
        }

        fun isComplete(): Boolean = synchronized(lock) { completed }
    }

    companion object {
        /** A healthy close takes milliseconds. Well under the 8 s the startup watchdog gives the next film. */
        const val TEARDOWN_PATIENCE_MS = 3_000L
        const val MAX_STUCK_CORES = 2
    }
}

/** Too many mpv cores are stuck closing to start another ([SerializedMpvInstanceGate.admitsNewCore]). */
internal class MpvCoresStuckException : IllegalStateException("too many mpv cores are stuck closing")

internal data class MpvInstanceGateSnapshot(
    val initializedInstances: Int,
    val waitingInstances: Int,
    val peakInitializedInstances: Int,
    val stuckInstances: Int = 0,
)

internal object AndroidMpvInstanceGate {
    val gate = SerializedMpvInstanceGate()
}
