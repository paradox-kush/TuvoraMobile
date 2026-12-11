package com.nuvio.app.features.iptv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * UX273 (DR-62): after a playlist switch the hub keeps the current tab only if the new playlist has it and it is
 * not known empty; otherwise Live TV. The old rule only checked that the tab was switched on, so a switch to a
 * playlist with no series could land on Series reading "Nothing here".
 */
class HubSwitchSectionTest {
    private val live = XtreamHubSection.LIVE
    private val movies = XtreamHubSection.MOVIES
    private val series = XtreamHubSection.SERIES
    private val all = setOf(live, movies, series)

    @Test
    fun `from Live TV to a playlist with live stays on Live TV`() {
        assertEquals(live, HubEntrySectionPolicy.afterSwitch(live, all, emptySet()), "Live stays Live")
    }

    @Test
    fun `from Series to a playlist known to have no series lands on Live TV`() {
        assertEquals(live, HubEntrySectionPolicy.afterSwitch(series, all, setOf(series)), "no series, so Live TV")
    }

    @Test
    fun `from Movies to a playlist with movies keeps Movies`() {
        assertEquals(movies, HubEntrySectionPolicy.afterSwitch(movies, all, emptySet()), "tab kept")
    }

    @Test
    fun `from Series to a playlist with series switched off lands on the first enabled tab`() {
        assertEquals(live, HubEntrySectionPolicy.afterSwitch(series, setOf(live, movies), emptySet()), "series disabled")
    }

    @Test
    fun `a kept tab that loads empty hands over once and never loops`() {
        val tried = mutableSetOf<XtreamHubSection>()
        // Movies kept after the switch, then proves empty.
        tried += movies
        val first = HubEntrySectionPolicy.advanceFrom(movies, all, tried)
        assertEquals(live, first, "first hand-over goes to Live TV")
        // Pretend the next tab also proves empty: the walk ends, it does not return to a tried tab.
        tried += live
        assertEquals(series, HubEntrySectionPolicy.advanceFrom(live, all, tried), "then the remaining tab")
        tried += series
        assertNull(HubEntrySectionPolicy.advanceFrom(series, all, tried), "every tab tried: stop")
    }
}
