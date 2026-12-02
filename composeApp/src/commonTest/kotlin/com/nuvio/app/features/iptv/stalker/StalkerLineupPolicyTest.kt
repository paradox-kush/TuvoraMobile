package com.nuvio.app.features.iptv.stalker

import com.nuvio.app.features.iptv.stalker.StalkerLineupPolicy.Action
import kotlin.test.Test
import kotlin.test.assertEquals

class StalkerLineupPolicyTest {
    private val hour = 3_600_000L
    private val now = 1_800_000_000_000L

    @Test
    fun nothingStoredWaitsForTheFetch() {
        assertEquals(Action.FETCH, StalkerLineupPolicy.decide(null, null, 0, now, force = false))
    }

    @Test
    fun aFreshLineupIsServed() {
        assertEquals(Action.SERVE_STORED, StalkerLineupPolicy.decide(now - 2 * hour, 26_000, 0, now, force = false))
    }

    @Test
    fun aDueLineupIsServedAndRefreshedInTheBackground() {
        // The 2026-12-02 report: a day-old 26k lineup must never make the viewer wait for the download.
        assertEquals(Action.SERVE_STORED_AND_REFRESH, StalkerLineupPolicy.decide(now - 24 * hour, 26_000, 0, now, force = false))
    }

    @Test
    fun thePlaylistsOwnIntervalDecidesWhenARefreshIsDue() {
        assertEquals(Action.SERVE_STORED, StalkerLineupPolicy.decide(now - 30 * hour, 10, 48, now, force = false))
        assertEquals(Action.SERVE_STORED_AND_REFRESH, StalkerLineupPolicy.decide(now - 50 * hour, 10, 48, now, force = false))
    }

    @Test
    fun aDueButEmptyStoredLineupWaitsForTheFetch() {
        assertEquals(Action.FETCH, StalkerLineupPolicy.decide(now - 24 * hour, 0, 0, now, force = false))
    }

    @Test
    fun anExplicitRefreshAlwaysFetches() {
        assertEquals(Action.FETCH, StalkerLineupPolicy.decide(now - hour, 26_000, 0, now, force = true))
    }
}
