package com.nuvio.app.features.livetv

import com.nuvio.app.features.livetv.GuideProgrammeSearchPolicy.Action
import com.nuvio.app.features.livetv.GuideProgrammeSearchPolicy.Channel
import com.nuvio.app.features.livetv.GuideProgrammeSearchPolicy.Hit
import com.nuvio.app.features.livetv.GuideProgrammeSearchPolicy.Timing
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GuideProgrammeSearchPolicyTest {
    private val hour = 60 * 60_000L
    private val day = 24 * hour
    private val now = 1_800_000_000_000L

    private val bbc = Channel("live:1", "BBC One", null, hasArchive = true, catchUpDays = 7)
    private val itv = Channel("live:2", "ITV", null, hasArchive = false, catchUpDays = 0)
    private val bbcHd = Channel("live:3", "BBC One HD", null, hasArchive = false, catchUpDays = 0)

    private val keys = mapOf("bbc1" to listOf(bbc, bbcHd), "itv" to listOf(itv))

    private fun search(query: String, hits: List<Hit>, canRecord: Boolean = true, canRemind: Boolean = true) =
        GuideProgrammeSearchPolicy.search(query, hits, keys, now, canRecord, canRemind)

    @Test
    fun `a one-letter query is not a programme search`() {
        assertEquals(emptyList(), GuideProgrammeSearchPolicy.queryTokens("n"))
        assertEquals(emptyList(), search("n", listOf(Hit("itv", "News", now - hour, now + hour))))
    }

    @Test
    fun `every word must appear and case and punctuation are ignored`() {
        val tokens = GuideProgrammeSearchPolicy.queryTokens("NEWS  10")
        assertTrue(GuideProgrammeSearchPolicy.matches("10 O'Clock News", tokens))
        assertFalse(GuideProgrammeSearchPolicy.matches("News at Six", tokens))
        assertTrue(GuideProgrammeSearchPolicy.matches("Doctor Who: The Specials", GuideProgrammeSearchPolicy.queryTokens("doctor who")))
    }

    @Test
    fun `airings of one show on several channels are one group`() {
        val groups = search(
            "match of the day",
            listOf(
                Hit("bbc1", "Match of the Day", now + 2 * hour, now + 3 * hour),
                Hit("itv", "MATCH OF THE DAY", now + day, now + day + hour),
            ),
        )
        assertEquals(1, groups.size)
        // A guide key feeding two channels lists the airing on both.
        assertEquals(setOf("live:1", "live:3", "live:2"), groups[0].airings.map { it.channel.contentId }.toSet())
    }

    @Test
    fun `airings run now then later soonest first then past most recent first`() {
        val groups = search(
            "news",
            listOf(
                Hit("bbc1", "News", now - 3 * hour, now - 2 * hour),
                Hit("bbc1", "News", now - day, now - day + hour),
                Hit("itv", "News", now + 5 * hour, now + 6 * hour),
                Hit("itv", "News", now + hour, now + 2 * hour),
                Hit("itv", "News", now - 10 * 60_000L, now + 20 * 60_000L),
            ),
        )
        val airings = groups.single().airings
        assertEquals(Timing.NOW, airings.first().timing)
        val later = airings.filter { it.timing == Timing.LATER }.map { it.startMs }
        assertEquals(later.sorted(), later)
        val past = airings.filter { it.timing == Timing.PAST }.map { it.startMs }
        assertEquals(past.sortedDescending(), past)
        assertEquals(listOf(Timing.NOW), airings.take(1).map { it.timing })
    }

    @Test
    fun `a past airing is listed only where it can be replayed`() {
        val groups = search(
            "film",
            listOf(
                Hit("bbc1", "Film", now - 3 * hour, now - 2 * hour),   // BBC One has archive; BBC One HD does not
                Hit("itv", "Film", now - 3 * hour, now - 2 * hour),    // no archive
                Hit("bbc1", "Film", now - 9 * day, now - 9 * day + hour), // outside the 7-day window
            ),
        )
        val past = groups.single().airings
        assertEquals(listOf("live:1"), past.map { it.channel.contentId })
        assertEquals(listOf(Action.REPLAY), past.single().actions)
    }

    @Test
    fun `actions follow timing and what this build can do`() {
        assertEquals(listOf(Action.WATCH), GuideProgrammeSearchPolicy.actionsFor(itv, now - 1, now + hour, now, canRecord = true, canRemind = true))
        assertEquals(listOf(Action.RECORD, Action.REMIND), GuideProgrammeSearchPolicy.actionsFor(itv, now + hour, now + 2 * hour, now, canRecord = true, canRemind = true))
        assertEquals(listOf(Action.REMIND), GuideProgrammeSearchPolicy.actionsFor(itv, now + hour, now + 2 * hour, now, canRecord = false, canRemind = true))
        assertEquals(emptyList(), GuideProgrammeSearchPolicy.actionsFor(itv, now + hour, now + 2 * hour, now, canRecord = false, canRemind = false))
    }

    @Test
    fun `the panel marking a programme archived makes it replayable`() {
        val actions = GuideProgrammeSearchPolicy.actionsFor(itv, now - 2 * hour, now - hour, now, canRecord = false, canRemind = false, programmeHasArchive = true)
        assertEquals(listOf(Action.REPLAY), actions)
    }

    @Test
    fun `exact titles rank before prefixes before word starts before any match`() {
        val groups = search(
            "news",
            listOf(
                Hit("itv", "Skynews Tonight", now + hour, now + 2 * hour),
                Hit("itv", "Late News Review", now + 2 * hour, now + 3 * hour),
                Hit("itv", "News at Ten", now + 3 * hour, now + 4 * hour),
                Hit("itv", "News", now + 5 * hour, now + 6 * hour),
            ),
        )
        assertEquals(listOf("News", "News at Ten", "Late News Review", "Skynews Tonight"), groups.map { it.title })
    }

    @Test
    fun `inside a tier a show on now comes first then the soonest`() {
        val groups = search(
            "quiz",
            listOf(
                Hit("itv", "Quiz Night", now + 3 * hour, now + 4 * hour),
                Hit("itv", "Quiz Time", now + hour, now + 2 * hour),
                Hit("bbc1", "Quiz Live", now - 5 * 60_000L, now + hour),
            ),
        )
        assertEquals(listOf("Quiz Live", "Quiz Time", "Quiz Night"), groups.map { it.title })
    }

    @Test
    fun `hits for channels not in the guide and degenerate rows are dropped`() {
        val groups = search(
            "news",
            listOf(
                Hit("hidden", "News", now + hour, now + 2 * hour),
                Hit("itv", "News", 0, hour),
                Hit("itv", "News", now + hour, now + hour),
            ),
        )
        assertEquals(emptyList(), groups)
    }

    @Test
    fun `the same airing reached twice is listed once`() {
        val hit = Hit("itv", "News", now + hour, now + 2 * hour)
        assertEquals(1, search("news", listOf(hit, hit)).single().airings.size)
    }

    @Test
    fun `groups and airings are capped`() {
        val many = (0 until 60).map { Hit("itv", "Show $it", now + hour + it, now + 2 * hour) }
        assertEquals(GuideProgrammeSearchPolicy.MAX_GROUPS, search("show", many).size)
        val one = (0 until 60).map { Hit("itv", "Show", now + hour + it * hour, now + 2 * hour + it * hour) }
        assertEquals(GuideProgrammeSearchPolicy.MAX_AIRINGS_PER_GROUP, search("show", one).single().airings.size)
    }

    @Test
    fun `the search window reaches back as far as the deepest catch-up window`() {
        assertEquals(now - 7 * day, GuideProgrammeSearchPolicy.searchWindow(now, 0).first)
        assertEquals(now - 3 * day, GuideProgrammeSearchPolicy.searchWindow(now, 3).first)
        assertEquals(now - 14 * day, GuideProgrammeSearchPolicy.searchWindow(now, 30).first)
        assertEquals(now + 7 * day, GuideProgrammeSearchPolicy.searchWindow(now, 3).last)
    }
}
