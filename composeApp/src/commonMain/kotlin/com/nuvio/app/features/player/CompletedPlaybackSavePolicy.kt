package com.nuvio.app.features.player

import com.nuvio.app.features.watchprogress.isWatchProgressComplete

/**
 * Whether a player progress save should be dropped because this playback already recorded the
 * current video as completed.
 *
 * After natural completion the player can report a stale snapshot: not ended, duration 0, position
 * near the end. That reads as NOT completed, and saving it would replace the completed entry with an
 * in-progress one locally and on remote. So once completion is recorded, non-completed saves for the
 * same video are skipped. Completed saves still pass: they are idempotent, and letting them through
 * means a completion first recorded by a local-only tick still reaches remote on the next flush.
 */
internal object CompletedPlaybackSavePolicy {
    fun shouldSkip(isCompleted: Boolean, completionRecorded: Boolean): Boolean =
        completionRecorded && !isCompleted

    data class Admission(val admitted: Boolean, val recordedForVideoId: String?)

    /**
     * The whole gate. [completionFraction] must be the one the repository saves with (the credits
     * marker and the source's bar), or the gate and the saved row disagree about "completed": a stop
     * between the 90% default and the credits would be recorded as completed here and every later
     * save of the same video, such as a seek back, dropped.
     */
    fun admit(
        videoId: String,
        recordedForVideoId: String?,
        positionMs: Long,
        durationMs: Long,
        isEnded: Boolean,
        completionFraction: Double?,
    ): Admission {
        val isCompleted = isWatchProgressComplete(
            positionMs = positionMs.coerceAtLeast(0L),
            durationMs = durationMs.coerceAtLeast(0L),
            isEnded = isEnded,
            completionFraction = completionFraction,
        )
        if (shouldSkip(isCompleted, recordedForVideoId == videoId)) return Admission(false, recordedForVideoId)
        return Admission(true, if (isCompleted) videoId else recordedForVideoId)
    }
}
