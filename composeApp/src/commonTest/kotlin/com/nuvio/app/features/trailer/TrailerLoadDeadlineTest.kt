package com.nuvio.app.features.trailer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Regression (UX438, 2026-12-07): a stalled googlevideo stream left the trailer sheet spinning at 00:00 for 60 s+
 * with no message. Every wait the trailer spinner shows must have a deadline that ends in "Unable to play trailer"
 * with Retry (repo-root CLAUDE.md, loading-deadline rule).
 */
class TrailerLoadDeadlineTest {

    @Test
    fun aStreamThatNeverStartsGetsTheStallDeadline() {
        assertEquals(
            TrailerLoadDeadline.STREAM_STALL_MS,
            TrailerLoadDeadline.deadlineMs(resolving = false, hasSource = true, hasError = false, streamLoading = true),
        )
    }

    @Test
    fun resolvingTheTrailerGetsABackstopPastTheExtractorsOwnTimeout() {
        val deadline = TrailerLoadDeadline.deadlineMs(resolving = true, hasSource = false, hasError = false, streamLoading = false)
        assertEquals(TrailerLoadDeadline.RESOLVE_BACKSTOP_MS, deadline)
        // The extractor's own 30 s timeout ("No playable trailer stream found.") must normally win.
        kotlin.test.assertTrue(TrailerLoadDeadline.RESOLVE_BACKSTOP_MS > 30_000L)
    }

    @Test
    fun aPlayingTrailerHasNoDeadline() {
        assertNull(TrailerLoadDeadline.deadlineMs(resolving = false, hasSource = true, hasError = false, streamLoading = false))
    }

    @Test
    fun anErrorAlreadyShownHasNoDeadline() {
        assertNull(TrailerLoadDeadline.deadlineMs(resolving = false, hasSource = true, hasError = true, streamLoading = true))
        assertNull(TrailerLoadDeadline.deadlineMs(resolving = true, hasSource = false, hasError = true, streamLoading = false))
    }

    @Test
    fun nothingToWaitForHasNoDeadline() {
        assertNull(TrailerLoadDeadline.deadlineMs(resolving = false, hasSource = false, hasError = false, streamLoading = true))
    }

    @Test
    fun progressRestartsTheStallClockOncePerSecondNotPerSnapshot() {
        assertEquals(TrailerLoadDeadline.progressKey(0L), TrailerLoadDeadline.progressKey(999L))
        kotlin.test.assertNotEquals(TrailerLoadDeadline.progressKey(999L), TrailerLoadDeadline.progressKey(1_000L))
    }
}
