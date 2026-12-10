package com.tuvora.tvos.player

import com.nuvio.app.features.player.MpvPlaybackFailure
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class TvPlaybackFailureTextTest {
    private val raw = "[stream] Failed to open http://10.0.2.2:8918/movie/u/p/42.mkv?token=abc\n[mpv] loading failed"

    @Test fun `a failed video never shows the engine text`() {
        val shown = TvPlaybackFailureText.viewerMessage(raw, isLive = false)
        assertEquals(TvPlaybackFailureText.VOD_FAILED, shown)
        assertFalse(shown.contains("://") || shown.contains("token") || shown.contains("mpv"), "raw engine text leaked: $shown")
    }

    @Test fun `a failed channel keeps the live sentence`() {
        assertEquals(TvLiveRelinkPolicy.CHANNEL_UNREACHABLE, TvPlaybackFailureText.viewerMessage(raw, isLive = true))
    }

    // Regression: a failed video said only "This video didn't play" with no reason, while libmpv had named one.
    @Test fun `a failed video names what libmpv reported`() {
        assertEquals(TvPlaybackFailureText.SERVER_UNAVAILABLE, TvPlaybackFailureText.vodHint(raw, MpvPlaybackFailure("loading failed")))
        assertEquals(
            TvPlaybackFailureText.INVALID_CONTENT,
            TvPlaybackFailureText.vodHint("[mpv] unrecognized file format", MpvPlaybackFailure("unrecognized file format")),
        )
        assertEquals(
            TvPlaybackFailureText.UNSUPPORTED_FORMAT,
            TvPlaybackFailureText.vodHint("[mpv] video output initialization failed", MpvPlaybackFailure("video output initialization failed")),
        )
    }

    @Test fun `an HTTP status keeps its own hint`() {
        val engine = "[ffmpeg] http: HTTP error 404 Not Found\n[mpv] loading failed"
        assertEquals(TvLiveStatusText.hintFor(engine), TvPlaybackFailureText.vodHint(engine, MpvPlaybackFailure("loading failed")))
    }

    @Test fun `no libmpv failure gives no hint`() {
        // The AVPlayer lane has no end-file reason; the card keeps its one fixed sentence and Retry.
        assertNull(TvPlaybackFailureText.vodHint(raw, failure = null))
    }

    @Test fun `the hint never carries engine text`() {
        val hint = TvPlaybackFailureText.vodHint(raw, MpvPlaybackFailure(null))!!
        assertFalse(hint.contains("://") || hint.contains("token") || hint.contains("mpv"), "raw engine text leaked: $hint")
    }
}
