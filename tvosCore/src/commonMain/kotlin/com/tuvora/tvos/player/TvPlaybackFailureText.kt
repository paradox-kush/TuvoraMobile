package com.tuvora.tvos.player

import com.nuvio.app.features.player.MpvNonHttpExplanationKind
import com.nuvio.app.features.player.MpvPlaybackFailure
import com.nuvio.app.features.player.MpvPlaybackFailurePolicy

/**
 * UX222 for Apple TV: the sentence the "Playback failed" card shows once every engine has given up.
 * The engine's error text (mpv's "Failed to open <url>", AVPlayer's NSError description) can carry the
 * stream address and its token, so it is never shown: a live channel gets the relink policy's sentence,
 * anything else one fixed sentence. The raw text still goes to the log, redacted.
 *
 * Why it failed rides the card's hint line ([vodHint]): the HTTP status hint when the engine names a status, else
 * what libmpv's own end-file reason means ([MpvPlaybackFailurePolicy], the same rule as Android TV and the phone).
 */
object TvPlaybackFailureText {
    const val VOD_FAILED = "This video didn't play. Retry, or pick another source."

    // The phone's string resources in English (player_error_source_invalid_content / _unsupported_format /
    // player_error_stream_unavailable), without their technical "[code]" slot: Apple TV's SwiftUI carries its own copy.
    const val INVALID_CONTENT =
        "The stream source returned invalid or unplayable content. The link may have expired or the server returned an error page instead of video."
    const val UNSUPPORTED_FORMAT = "This stream uses a format your device may not support. Try a different source."
    const val SERVER_UNAVAILABLE = "The stream server is currently unavailable. Try a different source."

    fun viewerMessage(engineError: String?, isLive: Boolean): String =
        if (isLive) TvLiveRelinkPolicy.viewerMessage(engineError) else VOD_FAILED

    fun reason(kind: MpvNonHttpExplanationKind): String = when (kind) {
        MpvNonHttpExplanationKind.InvalidContent -> INVALID_CONTENT
        MpvNonHttpExplanationKind.UnsupportedFormat -> UNSUPPORTED_FORMAT
        MpvNonHttpExplanationKind.OpenFailed -> SERVER_UNAVAILABLE
    }

    /**
     * The hint line under a failed video: the HTTP status hint when [engineError] names one, else the reason for
     * libmpv's end-file [failure] (null on the AVPlayer lane, or when the file did not end in a libmpv error).
     * Never the engine text itself.
     */
    fun vodHint(engineError: String?, failure: MpvPlaybackFailure?): String? =
        TvLiveStatusText.hintFor(engineError)
            ?: failure
                ?.takeIf { MpvPlaybackFailurePolicy.explainsVod(it, engineError, isLive = false) }
                ?.let { reason(MpvPlaybackFailurePolicy.kind(it)) }
}
