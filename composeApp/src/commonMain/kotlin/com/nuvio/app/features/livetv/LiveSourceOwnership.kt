package com.nuvio.app.features.livetv

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * Who owns the Live TV screen's source right now, so an automatic reconnect scheduled for one source can never act on
 * the source that replaced it.
 *
 * F-3 (sim pass 2026-12-03): a dead live channel scheduled its "re-open after the backoff" job; the viewer started a
 * Replay of a past programme on that same channel; the job woke ~14 s later, asked "same channel, not catching up?"
 * through a flag captured in the composition that scheduled it (still false), re-resolved the LIVE source and so
 * released the replay's player: black, no error, no Retry. The question has to be asked of the screen as it is
 * when the job fires, and the answer has to change on every source switch, not only on a zap.
 *
 * Every automatic reconnect / re-mint takes a [Ticket] when it is scheduled. A replay starting or ending, a zap, the
 * viewer's Retry or a newer reconnect supersedes it; [mayFire] is the check the job makes before it touches the source.
 * Confined to the screen's main-thread scope in practice; locked anyway, since a Kotlin/Native race is a crash.
 */
class LiveSourceOwnership {
    /** An automatic reconnect's claim on the live source: good only while nothing has switched the source since. */
    class Ticket internal constructor(internal val generation: Long, internal val contentId: String?)

    private val lock = SynchronizedObject()
    private var generation = 0L
    private var replay = false

    /** Whether a replay owns the screen (as last told by [onReplayStarted] / [onReplayEnded]). */
    val replayOnScreen: Boolean get() = synchronized(lock) { replay }

    /** A live reconnect is being scheduled for [contentId]; it supersedes any earlier one. */
    fun scheduleLiveReconnect(contentId: String?): Ticket = synchronized(lock) { Ticket(++generation, contentId) }

    /** A replay took the screen: the live channel's pending reconnect / re-mint work is dead. */
    fun onReplayStarted() = supersede { replay = true }

    /** The replay left the screen: the live channel is re-resolved afresh, never by a reconnect that predates the replay. */
    fun onReplayEnded() = supersede { replay = false }

    /** Mirrors the screen's replay state; supersedes only on a change. */
    fun onReplayOnScreen(onScreen: Boolean) {
        if (onScreen == replayOnScreen) return
        if (onScreen) onReplayStarted() else onReplayEnded()
    }

    /** A zap: the next channel never inherits this one's reconnect. */
    fun onChannelChanged() = supersede {}

    /** The viewer's Retry re-resolves now; a reconnect waiting out its backoff must not mint a second time. */
    fun onUserRetry() = supersede {}

    /** Whether the reconnect that took [ticket] may still act on the screen showing [currentContentId]. */
    fun mayFire(ticket: Ticket, currentContentId: String?): Boolean = synchronized(lock) {
        ticket.generation == generation && !replay && ticket.contentId == currentContentId
    }

    private inline fun supersede(change: () -> Unit) = synchronized(lock) {
        change()
        generation++
        Unit
    }
}

/**
 * The deadline for a replay that played and then stopped moving: Failed + Retry after [STALL_MS] without progress,
 * never a black or frozen picture with no word (bounded-load rule; F-3 sat black forever). A viewer pause and a
 * recording that reached its end are not stalls. The owner samples it on a short tick while the screen is RESUMED
 * (so background time is not stall time) and calls [reset] on Retry or a new attempt.
 */
class ReplayStallPolicy {
    /** [wantsToPlay]: playing or buffering, or the replay is on screen with no picture source at all. */
    data class Sample(val positionMs: Long, val wantsToPlay: Boolean, val ended: Boolean)

    enum class Decision { WAIT, FAIL }

    private var lastPositionMs: Long? = null
    private var unchangedSinceMs = 0L
    private var failed = false

    fun sample(nowMs: Long, sample: Sample): Decision {
        if (failed) return Decision.FAIL
        if (!sample.wantsToPlay || sample.ended) {
            lastPositionMs = null
            return Decision.WAIT
        }
        if (sample.positionMs != lastPositionMs) {
            lastPositionMs = sample.positionMs
            unchangedSinceMs = nowMs
            return Decision.WAIT
        }
        if (nowMs - unchangedSinceMs < STALL_MS) return Decision.WAIT
        failed = true
        return Decision.FAIL
    }

    fun reset() {
        lastPositionMs = null
        unchangedSinceMs = 0L
        failed = false
    }

    companion object {
        /** No progress for this long while wanting to play is a stall (longer than an archive's slow rebuffer). */
        const val STALL_MS = 30_000L

        /** How often the owner samples. */
        const val POLL_MS = 1_000L
    }
}
