package com.tuvora.tvos.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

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
}
