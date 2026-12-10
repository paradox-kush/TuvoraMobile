package com.nuvio.app.features.player

/**
 * A resume opens a file mid-way, which costs the provider extra ranged requests (container index at
 * the end of the file, then the jump to the saved position). Some IPTV panels answer each of those in
 * tens of seconds, so a resume can sit on the loading screen for a minute or more while a start from
 * 0:00 would play almost at once (seen on a real panel: ~1 min on iPad, ~1m46s on Onn). The loading
 * screen says it is resuming, and after [START_OVER_OFFER_AFTER_MS] without a first frame it offers
 * "Start from beginning" so the viewer is never left waiting on a spinner with no way out.
 */
internal object ResumeLoadPolicy {
    const val START_OVER_OFFER_AFTER_MS = 15_000L

    /**
     * A percent-only resume (MDBList/Simkl progress with no runtime) opens at position 0 and carries the
     * saved spot as [initialProgressFraction], placed by the first seek; it is as much a resume as a
     * saved position and gets the same message and way out.
     */
    fun isResumeLoad(initialPositionMs: Long, isLive: Boolean, initialProgressFraction: Float? = null): Boolean =
        !isLive && (initialPositionMs > 0L || (initialProgressFraction ?: 0f) > 0f)

    /** Where the loading screen says it resumes: the saved time, or the saved percentage when only that is known. */
    fun resumePointLabel(
        initialPositionMs: Long,
        initialProgressFraction: Float?,
        formatTime: (Long) -> String,
    ): String {
        val fraction = initialProgressFraction ?: 0f
        return if (initialPositionMs <= 0L && fraction > 0f) {
            "${(fraction.coerceAtMost(1f) * 100f).toInt()}%"
        } else {
            formatTime(initialPositionMs)
        }
    }

    fun offerStartOver(isResumeLoad: Boolean, firstFrameShown: Boolean, loadingForMs: Long): Boolean =
        isResumeLoad && !firstFrameShown && loadingForMs >= START_OVER_OFFER_AFTER_MS

    /**
     * Whether playback has really begun: a frame was drawn ([videoProgressTicks], normalised across
     * engines), or, for audio-only streams, the position moved on from where it opened. "The file
     * opened" is not enough — a slow provider stalls after the open, on the jump to the saved spot.
     */
    fun playbackStarted(videoProgressTicks: Long, hasVideoTrack: Boolean, positionMs: Long, initialPositionMs: Long): Boolean =
        if (hasVideoTrack) videoProgressTicks > 0L else positionMs >= initialPositionMs + AUDIO_STARTED_AFTER_MS

    private const val AUDIO_STARTED_AFTER_MS = 1_000L
}
