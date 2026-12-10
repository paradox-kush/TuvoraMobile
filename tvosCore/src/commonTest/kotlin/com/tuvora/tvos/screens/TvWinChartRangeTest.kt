package com.tuvora.tvos.screens

import com.nuvio.app.features.sportsdetail.api.GameDetail
import com.nuvio.app.features.sportsdetail.api.GameState
import com.nuvio.app.features.sportsdetail.api.Side
import com.nuvio.app.features.sportsdetail.api.TeamsHeader
import com.nuvio.app.features.sportsdetail.api.WinPoint
import com.nuvio.app.features.sportsdetail.api.WinProbabilityBlock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** DR-67 / UX379 on Apple TV: the chart's y-window comes from core, and the chart takes the left column's spare height. */
class TvWinChartRangeTest {
    private fun model(vararg history: WinPoint, home: Int = 55): TvGameScreenModel {
        val d = GameDetail(
            gameId = "g", sport = "Ice Hockey", leagueId = "1", leagueName = "L", state = GameState.LIVE,
            header = TeamsHeader(Side("Home Club", short = "HOM"), Side("Away Club", short = "AWY")),
            blocks = listOf(WinProbabilityBlock(homePercent = home, history = history.toList())),
        )
        return TvGameScreenModel.from(d, 1_000_000L, false)
    }

    @Test fun `a 52 to 61 market is windowed 45 to 70 with the even line inside`() {
        val c = model(WinPoint(1, 52), WinPoint(2, 56), WinPoint(3, 61), home = 61).winCard!!
        assertEquals(45, c.rangeLow)
        assertEquals(70, c.rangeHigh)
        assertTrue(c.referenceInRange)
    }

    @Test fun `the even line is dropped when the window excludes it`() {
        val c = model(WinPoint(1, 80), WinPoint(2, 86), home = 86).winCard!!
        assertEquals(70, c.rangeLow)
        assertFalse(c.referenceInRange)
    }

    @Test fun `spare column height goes to the chart up to 96 dp`() {
        assertEquals(58, TvLeftColumnFit.chartDp(TvLeftColumnFit.AVAILABLE - 10, showChart = true))
        assertEquals(96, TvLeftColumnFit.chartDp(TvLeftColumnFit.AVAILABLE - 200, showChart = true))
    }

    @Test fun `a full column keeps the chart at 48 dp`() {
        assertEquals(48, TvLeftColumnFit.chartDp(TvLeftColumnFit.AVAILABLE, showChart = true))
        assertEquals(48, TvLeftColumnFit.chartDp(TvLeftColumnFit.AVAILABLE + 5, showChart = true))
        assertEquals(48, TvLeftColumnFit.chartDp(0, showChart = false))
    }
}
