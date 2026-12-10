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
     * A resume opens at a saved position, or — for a percent-only resume (MDBList/Simkl, which know a
     * percentage but not the stream's runtime) — at 0 ms with a fraction the first seek places on the
     * stream's own duration. Both are resumes.
     */
    fun isResumeLoad(initialPositionMs: Long, initialProgressFraction: Float?, isLive: Boolean): Boolean =
        !isLive && (initialPositionMs > 0L || (initialProgressFraction ?: 0f) > 0f)

    /** Where the resume lands, for "Resuming at…"; null while a percent-only resume's duration is unknown. */
    fun resumeAtMs(initialPositionMs: Long, initialProgressFraction: Float?, durationMs: Long): Long? = when {
        initialPositionMs > 0L -> initialPositionMs
        initialProgressFraction != null && initialProgressFraction > 0f && durationMs > 0L ->
            (durationMs * initialProgressFraction.toDouble()).toLong()
        else -> null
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
