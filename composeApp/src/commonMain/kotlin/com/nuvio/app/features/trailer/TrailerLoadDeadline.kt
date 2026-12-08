package com.nuvio.app.features.trailer

/**
 * Fork (UX438): how long the trailer player's spinner may stay up before it ends in "Unable to play trailer" with
 * Retry. Repo-root CLAUDE.md, "every loading state has a deadline and a terminal outcome": a stalled googlevideo
 * stream used to leave the sheet spinning at 00:00 for good.
 *
 *  - Resolving the YouTube streams: the extractor already gives up at 30 s with its own message, so this is only the
 *    UI's backstop for a call that never returns.
 *  - The stream: a STALL deadline. Any playhead progress ([progressKey]) restarts it, so a slow start that is moving
 *    is never cut off; a mid-trailer rebuffer that never recovers ends the same way.
 */
internal object TrailerLoadDeadline {
    const val STREAM_STALL_MS: Long = 20_000L
    const val RESOLVE_BACKSTOP_MS: Long = 35_000L

    /** The wait the spinner is showing for, from now, or null when nothing is waiting (playing, failed, idle). */
    fun deadlineMs(resolving: Boolean, hasSource: Boolean, hasError: Boolean, streamLoading: Boolean): Long? = when {
        hasError -> null
        resolving -> RESOLVE_BACKSTOP_MS
        hasSource && streamLoading -> STREAM_STALL_MS
        else -> null
    }

    /** Playhead progress at one-second grain: a change restarts the stall clock. */
    fun progressKey(positionMs: Long): Long = positionMs / 1_000L
}
