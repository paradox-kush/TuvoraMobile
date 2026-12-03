package com.nuvio.app.features.iptv

import com.nuvio.app.features.iptv.IptvRecentlyAddedPolicy.Candidate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** F60: what the IPTV hub's Recently-added row may show, and what counts as a real "added" stamp. */
class IptvRecentlyAddedPolicyTest {

    private val day = 24L * 60 * 60 * 1000
    private val now = 1_764_547_200_000L // 2025-12-01T00:00:00Z
    private val all: (String?) -> Boolean = { true }

    private fun c(sid: Int, daysAgo: Long, cat: String? = "1", adult: Boolean = false) =
        Candidate(sid, now - daysAgo * day, cat, adult)

    @Test
    fun parsesEpochSecondsAsQuotedOrBare() {
        assertEquals(1_733_011_200_000L, IptvRecentlyAddedPolicy.parseTimestampMs("1733011200"))
        assertEquals(1_733_011_200_000L, IptvRecentlyAddedPolicy.parseTimestampMs(" 1733011200 "))
    }

    @Test
    fun keepsEpochMillisecondsAsIs() {
        assertEquals(1_733_011_200_000L, IptvRecentlyAddedPolicy.parseTimestampMs("1733011200000"))
    }

    @Test
    fun rejectsMissingZeroAndNonNumericStamps() {
        assertNull(IptvRecentlyAddedPolicy.parseTimestampMs(null))
        assertNull(IptvRecentlyAddedPolicy.parseTimestampMs(""))
        assertNull(IptvRecentlyAddedPolicy.parseTimestampMs("0"))
        assertNull(IptvRecentlyAddedPolicy.parseTimestampMs("-5"))
        assertNull(IptvRecentlyAddedPolicy.parseTimestampMs("2024-12-01 10:00:00"))
        assertNull(IptvRecentlyAddedPolicy.parseTimestampMs("null"))
    }

    @Test
    fun ordersNewestFirstAndTiesByHigherSid() {
        val out = IptvRecentlyAddedPolicy.select(listOf(c(1, 5), c(2, 1), c(3, 1), c(4, 10)), now, emptySet(), all)
        assertEquals(listOf(3, 2, 1, 4), out.map { it.sid })
    }

    @Test
    fun dropsStampsOutsideTheWindowAndFarFutureStamps() {
        val future = Candidate(9, now + 3 * day, "1", false)
        val slightlyAhead = Candidate(8, now + day / 2, "1", false)
        val out = IptvRecentlyAddedPolicy.select(listOf(c(1, 31), c(2, 29), future, slightlyAhead), now, emptySet(), all)
        assertEquals(listOf(8, 2), out.map { it.sid })
    }

    @Test
    fun leavesOutAdultTitles() {
        val out = IptvRecentlyAddedPolicy.select(listOf(c(1, 1, adult = true), c(2, 2)), now, emptySet(), all)
        assertEquals(listOf(2), out.map { it.sid })
    }

    @Test
    fun leavesOutHiddenGroupsAndCategoriesTheSelectionExcludes() {
        val candidates = listOf(c(1, 1, "hidden"), c(2, 1, "off"), c(3, 1, "on"), c(4, 1, null))
        val out = IptvRecentlyAddedPolicy.select(candidates, now, setOf("hidden"), allowedBySelection = { it == "on" || it == "hidden" })
        assertEquals(listOf(3), out.map { it.sid })
    }

    @Test
    fun filtersBeforeTheCapSoHiddenTitlesNeverCrowdOutShownOnes() {
        val hidden = (1..50).map { c(1000 + it, 0, "hidden") }
        val shown = (1..5).map { c(it, 3, "on") }
        val out = IptvRecentlyAddedPolicy.select(hidden + shown, now, setOf("hidden"), all, cap = 5)
        assertEquals(5, out.size)
        assertTrue(out.all { it.categoryId == "on" })
    }

    @Test
    fun capsAndDedupesSids() {
        val out = IptvRecentlyAddedPolicy.select((1..100).map { c(it, (it % 20).toLong()) } + c(1, 0), now, emptySet(), all)
        assertEquals(IptvRecentlyAddedPolicy.CAP, out.size)
        assertEquals(out.size, out.map { it.sid }.toSet().size)
        // Ties on the newest stamp (sids 20/40/60/80/100 and the duplicate sid 1) go to the higher sid first.
        assertEquals(100, out.first().sid)
        // The duplicate sid is kept once, as its newest copy.
        assertEquals(1, out.count { it.sid == 1 })
        assertEquals(now, out.single { it.sid == 1 }.addedAtMs)
    }

    @Test
    fun noStampedTitleMeansNoRow() {
        assertFalse(IptvRecentlyAddedPolicy.offersRow(catalogSize = 5000, inWindowCount = 0))
        assertTrue(IptvRecentlyAddedPolicy.offersRow(catalogSize = 5000, inWindowCount = 120))
    }

    @Test
    fun aCatalogWideRestampIsNotNewTitles() {
        assertTrue(IptvRecentlyAddedPolicy.isRestamp(catalogSize = 10_000, inWindowCount = 9_800))
        assertFalse(IptvRecentlyAddedPolicy.offersRow(catalogSize = 10_000, inWindowCount = 9_800))
        // A small catalog is not judged: a new provider's first month is genuinely all new.
        assertTrue(IptvRecentlyAddedPolicy.offersRow(catalogSize = 50, inWindowCount = 50))
    }

    @Test
    fun theWindowNeverReachesBeforeThePlausibleFloor() {
        val w = IptvRecentlyAddedPolicy.window(IptvRecentlyAddedPolicy.MIN_PLAUSIBLE_MS + day)
        assertEquals(IptvRecentlyAddedPolicy.MIN_PLAUSIBLE_MS, w.fromMs)
    }

    @Test
    fun xtreamVodRowsCarryTheAddedStampAndAdultFlag() {
        val json = Json { ignoreUnknownKeys = true }
        val o = json.parseToJsonElement(
            """{"stream_id":"7","name":"New Film (2024)","added":"1733011200","is_adult":"1","category_id":"3"}"""
        ) as JsonObject
        val item = XtreamClient.parseVodIndexItem(o)!!
        assertEquals(1_733_011_200_000L, item.addedAtMs)
        assertTrue(item.adult)
        val plain = XtreamClient.parseVodIndexItem(json.parseToJsonElement("""{"stream_id":8,"name":"Old"}""") as JsonObject)!!
        assertNull(plain.addedAtMs)
        assertFalse(plain.adult)
    }

    @Test
    fun xtreamSeriesRowsUseLastModifiedNotTheReleaseDate() {
        val json = Json { ignoreUnknownKeys = true }
        val o = json.parseToJsonElement(
            """{"series_id":4,"name":"Show","releaseDate":"2019-05-01","last_modified":1733011200}"""
        ) as JsonObject
        val item = XtreamClient.parseSeriesIndexItem(o)!!
        assertEquals(1_733_011_200_000L, item.addedAtMs)
        assertEquals(2019, item.year)
    }
}
