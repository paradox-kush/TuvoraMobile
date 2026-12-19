package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VodErrorRetryPolicyTest {
    private val expired = setOf("page error", "xml error")

    // 12-19 sim pass: the phone's expired-link error said "Retry" but showed only Send report and Go back.
    @Test
    fun anExpiredLinkErrorOnAMovieOffersRetry() {
        assertTrue(VodErrorRetryPolicy.offersRetry(message = "xml error", isLive = false, isTorrent = false, retryableMessages = expired))
        assertTrue(VodErrorRetryPolicy.offersRetry(message = "page error", isLive = false, isTorrent = false, retryableMessages = expired))
    }

    @Test
    fun otherErrorsLiveAndTorrentKeepTheirOwnRetryRules() {
        assertFalse(VodErrorRetryPolicy.offersRetry(message = "HTTP 404", isLive = false, isTorrent = false, retryableMessages = expired), "other error")
        assertFalse(VodErrorRetryPolicy.offersRetry(message = null, isLive = false, isTorrent = false, retryableMessages = expired), "no error")
        assertFalse(VodErrorRetryPolicy.offersRetry(message = "xml error", isLive = true, isTorrent = false, retryableMessages = expired), "live has its reconnect Retry")
        assertFalse(VodErrorRetryPolicy.offersRetry(message = "xml error", isLive = false, isTorrent = true, retryableMessages = expired), "torrent has its own Retry")
    }
}
