package com.nuvio.app.features.recordings.internal

import com.nuvio.app.features.recordings.api.FireResult
import com.nuvio.app.features.recordings.api.RecordingProblem

/** Why Android, not the user or the stream, ended or refused a recording. */
internal enum class RecordingStopCause {
    /** The start from the background was refused, or startForeground() was (no exemption at that moment). */
    FOREGROUND_REFUSED,

    /** Android 15+: the dataSync foreground-service budget (6 h in 24 h) ran out; Service.onTimeout was called. */
    TIME_LIMIT,
}

/** What the notification says. [title] names the programme. */
internal data class RecordingStopNotice(val title: String, val text: String)

/**
 * Maps a system stop to the problem the Recordings screen shows (and Retry offers) and to the notification naming the
 * programme. Pure: no Android, so the wording and the mapping are tested on the JVM.
 */
internal object RecordingSystemStopPolicy {
    fun problemFor(cause: RecordingStopCause): RecordingProblem = when (cause) {
        RecordingStopCause.FOREGROUND_REFUSED -> RecordingProblem.BACKGROUND_REFUSED
        RecordingStopCause.TIME_LIMIT -> RecordingProblem.TIME_LIMIT
    }

    /**
     * Why startForeground() was refused. Once the dataSync budget is spent, Android refuses every new dataSync start
     * with "Time limit already exhausted for foreground service type dataSync" until the user opens the app
     * (developer.android.com/develop/background-work/services/fgs/timeout); anything else is a background refusal.
     */
    fun causeOfRefusal(message: String?): RecordingStopCause =
        if (message?.contains("time limit", ignoreCase = true) == true) RecordingStopCause.TIME_LIMIT
        else RecordingStopCause.FOREGROUND_REFUSED

    /**
     * [programme] the title (null when the schedule is gone: "a scheduled programme"). [result] what the repository made of
     * the stop: [FireResult.Saved] means footage was kept as a (shorter) recording.
     */
    fun notice(cause: RecordingStopCause, programme: String?, result: FireResult?): RecordingStopNotice {
        val name = programme?.takeIf { it.isNotBlank() }
        return when (cause) {
            RecordingStopCause.FOREGROUND_REFUSED -> RecordingStopNotice(
                title = if (name != null) "Couldn't record $name" else "Couldn't record a scheduled programme",
                text = "Android didn't let Tuvora record in the background. Open Recordings to retry.",
            )
            RecordingStopCause.TIME_LIMIT -> RecordingStopNotice(
                title = if (name != null) "Recording of $name stopped" else "Recording stopped",
                text = if (result == FireResult.Saved) {
                    "Android's daily background limit was reached. The part recorded so far is saved."
                } else {
                    "Android's daily background limit was reached before anything was recorded. Open Recordings to retry."
                },
            )
        }
    }
}
