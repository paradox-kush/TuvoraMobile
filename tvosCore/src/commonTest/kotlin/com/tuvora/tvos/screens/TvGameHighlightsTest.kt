package com.tuvora.tvos.screens

import com.nuvio.app.features.sportsdetail.api.GameDetail
import com.nuvio.app.features.sportsdetail.api.GameState
import com.nuvio.app.features.sportsdetail.api.HighlightsBlock
import com.nuvio.app.features.sportsdetail.api.Side
import com.nuvio.app.features.sportsdetail.api.TeamsHeader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** S4: Apple TV's game screen gets Mobile's "Watch highlights" — played in the app when it can, a clear notice when not. */
class TvGameHighlightsTest {
    private fun model(vararg blocks: HighlightsBlock): TvGameScreenModel = TvGameScreenModel.from(
        GameDetail(
            gameId = "g", sport = "Soccer", leagueId = "1", leagueName = "L", state = GameState.FINAL,
            header = TeamsHeader(Side("Home Club", short = "HOM"), Side("Away Club", short = "AWY")), blocks = blocks.toList(),
        ),
        1_000_000L, false,
    )

    @Test fun `a media file plays in the app with no notice`() {
        val h = model(HighlightsBlock("https://cdn.example.com/hl.mp4", thumbnail = "https://cdn.example.com/t.jpg")).highlights
        assertNotNull(h)
        assertTrue(h.playable)
        assertNull(h.notice)
        assertEquals("https://cdn.example.com/t.jpg", h.thumbnail)
    }

    @Test fun `a youtube link is shown with a notice instead of a dead button`() {
        val h = model(HighlightsBlock("https://www.youtube.com/watch?v=abc")).highlights
        assertNotNull(h)
        assertFalse(h.playable)
        assertNotNull(h.notice)
    }

    @Test fun `no block or a blank link draws no highlights row`() {
        assertNull(model().highlights)
        assertNull(model(HighlightsBlock("  ")).highlights)
    }
}
