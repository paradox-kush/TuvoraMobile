package com.nuvio.app.features.player

/**
 * Whether a movie or episode's terminal error offers Retry on the error screen.
 *
 * 12-19 (sim pass): an expired add-on link (an answer that is a page or an error document, not media) ended on an
 * error that told the viewer to "Retry" while showing only Send report and Go back: Retry existed only for the start
 * deadline, a lost live stream and torrents. Errors whose wording promises Retry ([retryableMessages]) now get the
 * button. Live and torrent playback keep their own Retry paths.
 */
object VodErrorRetryPolicy {
    fun offersRetry(message: String?, isLive: Boolean, isTorrent: Boolean, retryableMessages: Set<String>): Boolean =
        message != null && !isLive && !isTorrent && message in retryableMessages
}
