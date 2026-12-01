package com.nuvio.app.features.iptv

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * Remembers that a playlist's panel is refusing `get_simple_data_table`, so the guide stops asking it.
 *
 * Why: the history fetch is one call per FOCUSED channel, and a failure stamps nothing (stamping it would read as
 * "this channel has no history" for six hours — [CatchUpEpgPolicy.FETCH_GATE_MS]). So when a panel refuses the
 * call (HTTP 403/429/451/502, or an error object instead of the table), every newly focused channel asked again:
 * PostHog showed one device log 10 `guide_history` failures inside ~4 s, each answered in ~100 ms. The refusal is
 * the PLAYLIST's, not the channel's, so it is remembered per playlist.
 *
 * The rules:
 *  - [FAILURE_THRESHOLD] consecutive failed fetches for one playlist (any channels) open a [COOLDOWN_MS] cooldown.
 *  - While it is open, [admit] answers false: the caller makes NO request and shows the history as Failed (never
 *    Empty — the panel did not say "no history"), and reports nothing (there was no load to report).
 *  - Any successful fetch for the playlist (Loaded or Empty) resets its count and closes the cooldown.
 *  - When the cooldown runs out, the next fetch is admitted; one more failure re-opens it straight away (the count
 *    is still at the threshold), a success clears it.
 *  - The viewer's explicit Retry is admitted through an open cooldown, once per press. Its failure re-opens the
 *    cooldown from that moment.
 *  - A fetch that never finished (the caller left: focus moved, screen closed) is neither — record nothing.
 *
 * State is per playlist id and dropped with [forget] (the playlist's options changed, or it was removed). Pure but
 * for the injected [clock], so every rule is tested without real time; thread-safe because the guide asks from
 * several coroutines (and Apple TV's prefetch queue).
 */
class GuideHistoryRefusalPolicy(private val clock: () -> Long) {

    private class Refusals(var consecutiveFailures: Int, var cooldownUntilMs: Long)

    private val lock = SynchronizedObject()
    private val byPlaylist = HashMap<String, Refusals>()

    /** Whether a history fetch for [playlistId] may go to the network now. [userRetry] = the viewer pressed Retry. */
    fun admit(playlistId: String, userRetry: Boolean = false): Boolean = synchronized(lock) {
        if (userRetry) return@synchronized true
        val state = byPlaylist[playlistId] ?: return@synchronized true
        clock() >= state.cooldownUntilMs
    }

    /** A fetch for [playlistId] answered (rows or a well-formed empty table): the panel is serving it. */
    fun recordSuccess(playlistId: String): Unit = synchronized(lock) {
        byPlaylist.remove(playlistId)
        Unit
    }

    /** A fetch for [playlistId] ended Failed (refused, unparseable, or past its deadline). */
    fun recordFailure(playlistId: String): Unit = synchronized(lock) {
        val state = byPlaylist.getOrPut(playlistId) { Refusals(consecutiveFailures = 0, cooldownUntilMs = 0L) }
        state.consecutiveFailures++
        if (state.consecutiveFailures >= FAILURE_THRESHOLD) state.cooldownUntilMs = clock() + COOLDOWN_MS
    }

    /** Drops everything remembered for [playlistId]. */
    fun forget(playlistId: String): Unit = synchronized(lock) {
        byPlaylist.remove(playlistId)
        Unit
    }

    companion object {
        /** Three in a row, across any channels: one flaky answer is not a refusal, a run of them is. */
        const val FAILURE_THRESHOLD = 3

        /** Long enough to stop a zapping burst hammering a refusing panel; short enough that a recovered one is back soon. */
        const val COOLDOWN_MS = 10L * 60 * 1000
    }
}
