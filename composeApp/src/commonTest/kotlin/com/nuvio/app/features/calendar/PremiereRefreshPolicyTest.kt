package com.nuvio.app.features.calendar

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PremiereRefreshPolicyTest {

    @Test
    fun premieresOffMakesNoRequest() {
        assertFalse(PremiereRefreshPolicy.shouldWatch(showPremieresInCw = false))
        assertEquals(emptySet(), PremiereRefreshPolicy.idsToRefresh(showPremieresInCw = false, dueIds = setOf("tt1", "tt2")))
    }

    @Test
    fun premieresOnRefreshesOnlyTheDueIds() {
        assertTrue(PremiereRefreshPolicy.shouldWatch(showPremieresInCw = true))
        assertEquals(setOf("tt1"), PremiereRefreshPolicy.idsToRefresh(showPremieresInCw = true, dueIds = setOf("tt1")))
        assertEquals(emptySet(), PremiereRefreshPolicy.idsToRefresh(showPremieresInCw = true, dueIds = emptySet()))
    }

    /** Opening upstream's episode calendar must not look premieres up behind a toggle that is off. */
    @Test
    fun premieresOffAreNotTrackedByTheEpisodeCalendar() {
        assertEquals(emptyList<String>(), PremiereRefreshPolicy.premieresToTrack(showPremieresInCw = false, candidates = listOf("tt1", "tt2")))
    }

    @Test
    fun premieresOnAreTrackedAsGiven() {
        assertEquals(listOf("tt1", "tt2"), PremiereRefreshPolicy.premieresToTrack(showPremieresInCw = true, candidates = listOf("tt1", "tt2")))
    }
}
