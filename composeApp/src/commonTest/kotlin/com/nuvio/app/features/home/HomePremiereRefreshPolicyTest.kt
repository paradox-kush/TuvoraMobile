package com.nuvio.app.features.home

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HomePremiereRefreshPolicyTest {
    private val due = setOf("tt0903747", "tt0944947")

    @Test
    fun premieres_off_fetches_nothing() {
        assertTrue(HomePremiereRefreshPolicy.idsToRefresh(showPremieresInCw = false, dueIds = due).isEmpty())
    }

    @Test
    fun premieres_on_fetches_only_the_due_series() {
        assertEquals(due, HomePremiereRefreshPolicy.idsToRefresh(showPremieresInCw = true, dueIds = due))
    }

    @Test
    fun nothing_due_fetches_nothing() {
        assertTrue(HomePremiereRefreshPolicy.idsToRefresh(showPremieresInCw = true, dueIds = emptySet()).isEmpty())
    }
}
