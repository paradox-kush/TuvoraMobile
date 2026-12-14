package com.nuvio.app.features.livetv

import com.nuvio.app.features.iptv.BoundedLoad
import com.nuvio.app.features.iptv.LoadStatus
import com.nuvio.app.features.iptv.LoadSurface
import com.nuvio.app.features.iptv.stalker.StalkerReplayFailure

/**
 * UX277 / DR-65: what the player area shows while a replay is being opened (a fresh Stalker link minted, an
 * archive walk started), decided without the screen.
 *
 * The open is a [LoadStatus] begun through [BoundedLoad] (R7: never a hand-written flag) and ended by the
 * [ReplayStart] result. [LoadSurface.LIVE_RESOLVE] gives it its 20 s deadline, and the screen reads it through
 * `rememberEffectiveLoadStatus`, so an open that never returns still ends as Failed with Retry.
 */
internal object ReplayOpenPolicy {
    /** A first press stays quiet this long before "Opening replay…" shows (Apple TV's pending dialog); a Retry shows at once. */
    const val REVEAL_AFTER_MS = 1_000L

    /**
     * DR-65 (proposed) / UX281: Retry only when asking again can change the answer. A portal that says it has no
     * recording of the programme will say so again, so that failure is shown without Retry (as on Android TV).
     * Null (a live failure, or a replay failure with no portal reason) keeps Retry.
     */
    fun offersRetry(failure: StalkerReplayFailure?): Boolean = failure != StalkerReplayFailure.NOTHING_TO_PLAY

    /**
     * Whether "Opening replay…" is on screen at [nowMs]: only while the open is Loading AND within its deadline
     * (a Loading past it reads as Failed, whatever the work is doing), and for a first press only after [REVEAL_AFTER_MS].
     */
    fun showsOpening(status: LoadStatus, fromRetry: Boolean, nowMs: Long): Boolean {
        val effective = BoundedLoad.effectiveAt(status, nowMs)
        if (effective !is LoadStatus.Loading) return false
        return fromRetry || nowMs - effective.startedAtMs >= REVEAL_AFTER_MS
    }

    /** The status to publish when an open starts. */
    fun begin(nowMs: Long = BoundedLoad.clock()): LoadStatus = BoundedLoad.begin(LoadSurface.LIVE_RESOLVE, nowMs)

    /**
     * The status an open ends in. A refusal or a failed open is Failed (Retry), never empty; "no recording" is a
     * terminal answer with no Retry; a double press that asked nothing leaves nothing to show.
     */
    fun endedBy(result: ReplayStart): LoadStatus = when (result) {
        is ReplayStart.Started -> LoadStatus.Loaded
        ReplayStart.NoRecording -> LoadStatus.Empty
        ReplayStart.InFlight -> LoadStatus.Idle
        is ReplayStart.Failed -> LoadStatus.Failed(timedOut = result.timedOut)
        is ReplayStart.Refused -> LoadStatus.Failed(timedOut = false)
    }

    /**
     * "Couldn't open 'title'. reason." - what failed, then why. A blank title or reason falls back to [reason]
     * alone (or null), so the pill keeps its generic line rather than showing a half sentence.
     */
    inline fun failureLine(reason: String?, title: String, format: (title: String, reason: String) -> String): String? {
        if (reason.isNullOrBlank()) return null
        if (title.isBlank()) return reason
        return format(title, reason)
    }
}
