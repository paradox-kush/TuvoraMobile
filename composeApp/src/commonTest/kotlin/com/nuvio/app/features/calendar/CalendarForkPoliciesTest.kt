package com.nuvio.app.features.calendar

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CalendarForkPoliciesTest {
    private val none: (String) -> Boolean = { false }

    @Test
    fun cloudSyncStaysOffWhileBackendLacksRpcs() {
        assertFalse(CalendarCloudSyncPolicy.syncsRemote(signedInAccount = true))
        assertFalse(CalendarCloudSyncPolicy.syncsRemote(signedInAccount = false))
        assertTrue(CalendarCloudSyncPolicy.syncsRemote(signedInAccount = true, backendHasRpcs = true))
        assertFalse(CalendarCloudSyncPolicy.syncsRemote(signedInAccount = false, backendHasRpcs = true))
    }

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
