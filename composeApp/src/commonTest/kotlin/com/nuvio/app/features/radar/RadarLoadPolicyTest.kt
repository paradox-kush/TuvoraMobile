package com.nuvio.app.features.radar

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Sports loads end Loaded, Empty or Failed, and a failure is never drawn as "nothing here" (repo rule "every
 * loading state has a deadline and a terminal outcome"). Before this policy the radar feed dropped a failed fetch
 * on the floor (no rows, no message), a failed league page spun forever, a failed league/team search read
 * "nothing found", and a lineup whose every playlist failed read "none of your channels list this match".
 * kotlin.test: assertEquals(expected, actual, message).
 */
class RadarLoadPolicyTest {

    // --- the Sports feed ---------------------------------------------------------------------------------------

    @Test
    fun failed_feed_with_nothing_held_is_failed_not_empty() {
        assertEquals(
            RadarLoadPolicy.Status.Failed,
            RadarLoadPolicy.feed(hasTargets = true, hasContent = false, loading = false, failed = true),
            "a failed fetch with no fixtures held must offer Retry",
        )
    }

    @Test
    fun failed_feed_keeps_held_fixtures_on_screen() {
        assertEquals(
            RadarLoadPolicy.Status.Loaded,
            RadarLoadPolicy.feed(hasTargets = true, hasContent = true, loading = false, failed = true),
            "offline shows the cache: a failed refresh never hides fixtures already held",
        )
    }

    @Test
    fun feed_in_flight_with_nothing_held_is_loading() {
        assertEquals(
            RadarLoadPolicy.Status.Loading,
            RadarLoadPolicy.feed(hasTargets = true, hasContent = false, loading = true, failed = true),
            "a Retry in flight shows the skeleton again",
        )
    }

    @Test
    fun feed_with_nothing_followed_is_idle() {
        assertEquals(
            RadarLoadPolicy.Status.Idle,
            RadarLoadPolicy.feed(hasTargets = false, hasContent = false, loading = false, failed = true),
            "with nothing followed the follow call-to-action owns the screen",
        )
    }

    @Test
    fun feed_that_loaded_nothing_upcoming_is_loaded() {
        assertEquals(
            RadarLoadPolicy.Status.Loaded,
            RadarLoadPolicy.feed(hasTargets = true, hasContent = false, loading = false, failed = false),
            "a good fetch with no games coming up is a real empty slate",
        )
    }

    // --- a league page -----------------------------------------------------------------------------------------

    @Test
    fun failed_league_page_is_failed_not_a_forever_spinner() {
        assertEquals(RadarLoadPolicy.Status.Failed, RadarLoadPolicy.league(loaded = false, failed = true), "league fetch failed")
    }

    @Test
    fun league_page_loads_then_loaded() {
        assertEquals(RadarLoadPolicy.Status.Loading, RadarLoadPolicy.league(loaded = false, failed = false), "in flight")
        assertEquals(RadarLoadPolicy.Status.Loaded, RadarLoadPolicy.league(loaded = true, failed = false), "held")
        assertEquals(RadarLoadPolicy.Status.Loaded, RadarLoadPolicy.league(loaded = true, failed = true), "held beats a later failure")
    }

    // --- league and team search --------------------------------------------------------------------------------

    @Test
    fun failed_search_is_failed_not_nothing_found() {
        assertEquals(RadarLoadPolicy.Search.Failed, RadarLoadPolicy.search<RadarLeague>(null), "null is the client's failure")
    }

    @Test
    fun search_that_found_nothing_is_empty() {
        assertEquals(RadarLoadPolicy.Search.Empty, RadarLoadPolicy.search(emptyList<RadarLeague>()), "a good empty answer")
    }

    @Test
    fun search_with_hits_carries_them() {
        val team = RadarTeam(id = "133604", name = "Arsenal")
        assertEquals(RadarLoadPolicy.Search.Results(listOf(team)), RadarLoadPolicy.search(listOf(team)), "hits")
    }

    @Test
    fun combined_search_fails_only_when_both_lanes_fail() {
        assertTrue(RadarLoadPolicy.searchFailed(leagues = null, teams = null), "both lanes failed")
        assertFalse(RadarLoadPolicy.searchFailed(leagues = emptyList<Any>(), teams = null), "one good lane answers")
        assertFalse(RadarLoadPolicy.searchFailed(leagues = null, teams = emptyList<Any>()), "one good lane answers")
    }

    // --- the channel lineup behind "Find channels" -------------------------------------------------------------

    @Test
    fun lineup_with_no_channels_and_a_failed_source_is_a_failure() {
        assertTrue(RadarLoadPolicy.lineupFailed(candidateCount = 0, failedSources = 1), "every source failed")
    }

    @Test
    fun lineup_with_channels_survives_one_failed_source() {
        assertFalse(RadarLoadPolicy.lineupFailed(candidateCount = 120, failedSources = 1), "partial lineup still matches")
    }

    @Test
    fun lineup_with_no_channels_and_no_failure_is_a_real_empty() {
        assertFalse(RadarLoadPolicy.lineupFailed(candidateCount = 0, failedSources = 0), "nothing visible is a real answer")
    }
}
