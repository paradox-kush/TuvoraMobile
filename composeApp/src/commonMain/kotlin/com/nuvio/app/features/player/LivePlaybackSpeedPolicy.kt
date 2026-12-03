package com.nuvio.app.features.player

/**
 * F58: playback speed in the live player. This covers catch-up replays and live that has been paused
 * or rewound (time-shift). It never applies at the live edge.
 *
 * At the live edge there is nothing ahead of the playhead to play faster through. Faster than 1x only
 * drains the buffer into a stall, and slower than 1x drifts away from "live" while the badge still
 * says LIVE. Media3 also switches off its own live speed control whenever the user speed is not
 * exactly 1.0 (`ExoPlayerImplInternal`: the adjustment runs only while `playbackParameters.speed == 1f`),
 * so a user speed at the edge would cost the latency control live depends on.
 *
 * Behind the edge, a time-shift or a replay is a recording, so any speed makes sense, until a fast
 * speed catches up with the newest media. Then playback drops back to 1x ([effectiveSpeed]).
 *
 * Pure: every platform's live player asks the same questions (TV, phone, Apple TV, desktop).
 */
object LivePlaybackSpeedPolicy {

    /** The phone and desktop live player's speeds (the cycle order of the phone's speed pill). */
    val SPEEDS: List<Float> = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)

    /**
     * How close to the newest media a faster-than-1x playhead may come before it drops to 1x.
     * This leaves a few seconds so the drop happens before the buffer empties, not after a stall.
     */
    const val CATCH_UP_HEADROOM_MS = 5_000L

    /**
     * Whether the speed control is offered at all.
     *
     * VOD always offers it. Live offers it only when the viewer is behind the edge: a catch-up replay,
     * or a channel that is paused or rewound in its time-shift buffer.
     */
    fun allowsSpeed(isLive: Boolean, isCatchUp: Boolean, isTimeShifted: Boolean): Boolean =
        !isLive || isCatchUp || isTimeShifted

    /** The next speed when the speed pill is tapped. It wraps after the fastest speed. A speed not in the list goes to the next listed one up. */
    fun next(current: Float): Float =
        SPEEDS.firstOrNull { it > current + EPSILON } ?: SPEEDS.first()

    /**
     * The speed the engine should run at now.
     *
     * @param requested what the viewer picked.
     * @param allowed [allowsSpeed] for the current position. When false, the result is 1x, so
     *   returning to the live edge (Go live, a channel change, leaving a replay) also resets the speed.
     * @param headroomMs how far the playhead is from the newest media that exists. Null means the
     *   end is not live (a finished recording or VOD). A faster speed with less than
     *   [CATCH_UP_HEADROOM_MS] of headroom drops to 1x. Slower speeds only add headroom, so they stay.
     */
    fun effectiveSpeed(requested: Float, allowed: Boolean, headroomMs: Long?): Float {
        if (!allowed) return NORMAL
        // Each platform keeps its own speed list (TV and Apple TV offer 0.25x); only the edge rule is shared.
        if (requested > NORMAL + EPSILON && headroomMs != null && headroomMs <= CATCH_UP_HEADROOM_MS) return NORMAL
        return requested
    }

    /**
     * The headroom of a catch-up replay, for [effectiveSpeed].
     *
     * A programme that has finished is fully recorded: null (no live end). One still airing exists
     * only up to now minus [edgeGuardMs] (the segments the panel has not written yet), measured on
     * the replay's own timeline, which starts at [streamStartMs].
     */
    fun replayHeadroomMs(
        streamStartMs: Long,
        windowEndMs: Long,
        positionMs: Long,
        nowMs: Long,
        edgeGuardMs: Long,
    ): Long? {
        if (windowEndMs <= nowMs) return null
        val newestMs = nowMs - edgeGuardMs - streamStartMs
        return (newestMs - positionMs).coerceAtLeast(0L)
    }

    const val NORMAL = 1f
    private const val EPSILON = 0.01f
}
