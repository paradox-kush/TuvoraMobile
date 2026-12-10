package com.nuvio.app.features.calendar

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CalendarForkPoliciesTest {
    private val none: (String) -> Boolean = { false }

    @Test
    fun cloudSyncIsOnForSignedInAccountsOnly() {
        // nuvio-backend 20261210130000_calendar_series_sync.sql ships the RPCs.
        assertTrue(CalendarCloudSyncPolicy.BACKEND_HAS_CALENDAR_RPCS)
        assertTrue(CalendarCloudSyncPolicy.syncsRemote(signedInAccount = true))
        assertFalse(CalendarCloudSyncPolicy.syncsRemote(signedInAccount = false))
        // The switch still turns it off whole (a build released before the backend had the RPCs).
        assertFalse(CalendarCloudSyncPolicy.syncsRemote(signedInAccount = true, backendHasRpcs = false))
    }

    @Test
    fun pushSendsOnlyPendingSeriesWhoseIdsMaySync() {
        val snapshot = CalendarSnapshot(
            series = listOf(
                series("tt0944947"),
                series("xtream:http://panel.example:8080|user:series:42"),
                series("srv1:conn:item"),
                series("tmdb:1399"),
            ),
            pending = setOf("tt0944947", "xtream:http://panel.example:8080|user:series:42", "srv1:conn:item"),
        )

        val rows = snapshot.pushRows(maySync = { CalendarIdPolicy.mayFetchSchedule(it, none, isServerId = { id -> id.startsWith("srv1:") }) })

        assertEquals(listOf("tt0944947"), rows.map { it.contentId })
    }

    @Test
    fun pushGuardUsesTheCalendarIdPolicyByDefault() {
        val snapshot = CalendarSnapshot(
            series = listOf(series("tt0944947"), series("XTREAM:acct:series:1")),
            pending = setOf("tt0944947", "XTREAM:acct:series:1"),
        )

        assertEquals(listOf("tt0944947"), snapshot.pushRows().map { it.contentId })
    }

    private fun series(id: String) = CalendarSeries(
        contentId = id,
        contentType = "series",
        fetchedAt = 1L,
        nextRefreshAt = 2L,
    )

    @Test
    fun publicIdsMayFetchSchedules() {
        assertTrue(CalendarIdPolicy.mayFetchSchedule("tt0944947", none, none))
        assertTrue(CalendarIdPolicy.mayFetchSchedule("tmdb:1399", none, none))
    }

    @Test
    fun iptvIdsNeverFetchSchedules() {
        assertFalse(CalendarIdPolicy.mayFetchSchedule("xtream:http://panel.example:8080|user:series:42", none, none))
        assertFalse(CalendarIdPolicy.mayFetchSchedule("XTREAM:acct:series:1", none, none))
    }

    @Test
    fun ownSourceAndMediaServerIdsNeverFetchSchedules() {
        assertFalse(CalendarIdPolicy.mayFetchSchedule("ms:server:user:item", isOwnContentId = { it.startsWith("ms:") }, isServerId = none))
        assertFalse(CalendarIdPolicy.mayFetchSchedule("server:abc", isOwnContentId = none, isServerId = { it.startsWith("server:") }))
        assertFalse(CalendarIdPolicy.mayFetchSchedule("  ", none, none))
    }
}
