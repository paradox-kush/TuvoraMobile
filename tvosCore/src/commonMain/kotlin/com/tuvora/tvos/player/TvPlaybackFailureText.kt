package com.tuvora.tvos.player

/**
 * UX222 for Apple TV: the sentence the "Playback failed" card shows once every engine has given up.
 * The engine's error text (mpv's "Failed to open <url>", AVPlayer's NSError description) can carry the
 * stream address and its token, so it is never shown: a live channel gets the relink policy's sentence,
 * anything else one fixed sentence. The raw text still goes to the log, redacted.
 */
object TvPlaybackFailureText {
    const val VOD_FAILED = "This video didn't play. Retry, or pick another source."

    fun viewerMessage(engineError: String?, isLive: Boolean): String =
        if (isLive) TvLiveRelinkPolicy.viewerMessage(engineError) else VOD_FAILED
}
