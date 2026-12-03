package com.nuvio.app.features.iptv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** kotlin.test argument order: assertEquals(expected, actual, message). */
class DuplicateChannelGroupingTest {

    private data class Row(val id: String, val name: String, val epg: String? = null)

    private fun group(rows: List<Row>, preferred: String? = null) =
        DuplicateChannelGrouping.group(rows, preferred) { DuplicateChannelGrouping.Candidate(it.id, it.name, it.epg) }
            .map { g -> g.all.map { it.id } }

    @Test
    fun `quality variants of one channel with no guide id collapse into one entry`() {
        val groups = group(listOf(Row("a", "BBC One HD"), Row("b", "Sky News"), Row("c", "BBC ONE FHD")))
        assertEquals(listOf(listOf("a", "c"), listOf("b")), groups, "HD and FHD are one channel")
    }

    @Test
    fun `same guide id across playlists groups even with a region prefix`() {
        val groups = group(listOf(Row("p1:1", "UK: BBC One HD", "bbc1.uk"), Row("p2:9", "BBC One", "BBC1.uk ")))
        assertEquals(listOf(listOf("p1:1", "p2:9")), groups, "guide id match ignores case and space; prefix allowed")
    }

    @Test
    fun `regional feeds sharing one guide id stay apart`() {
        val groups = group(listOf(Row("a", "BBC One London", "bbc1.uk"), Row("b", "BBC One North", "bbc1.uk")))
        assertEquals(2, groups.size, "London and North are different feeds")
    }

    @Test
    fun `different guide ids never group even with the same name`() {
        val groups = group(listOf(Row("a", "Discovery", "disc.uk"), Row("b", "Discovery", "disc.us")))
        assertEquals(2, groups.size, "two guide ids are two channels")
    }

    @Test
    fun `an id-less copy never chains two different guide ids together`() {
        val groups = group(
            listOf(Row("a", "Discovery", "disc.uk"), Row("b", "Discovery"), Row("c", "Discovery", "disc.us")),
        )
        assertEquals(2, groups.size, "the id-less copy joins one side only")
        assertEquals(listOf("a", "b"), groups.first(), "it joins the first group in input order")
    }

    @Test
    fun `without a guide id a prefix is not enough`() {
        val groups = group(listOf(Row("a", "UK: Discovery"), Row("b", "US: Discovery")))
        assertEquals(2, groups.size, "UK and US feeds stay apart without a guide id")
    }

    @Test
    fun `timeshift channels are not the live channel`() {
        val groups = group(listOf(Row("a", "Channel 4"), Row("b", "Channel 4 +1")))
        assertEquals(2, groups.size, "+1 is a different schedule")
    }

    @Test
    fun `a placeholder guide id shared by many channels is ignored`() {
        // With a real id the prefix rule would fold "UK BBC News" into "BBC News"; a junk id must not vouch for that.
        val rows = listOf(Row("c0", "BBC News", "none")) +
            (1..DuplicateChannelGrouping.JUNK_GUIDE_ID_BUCKET).map { Row("c$it", "UK BBC News", "none") }
        assertEquals(2, group(rows).size, "a junk id falls back to exact names")
    }

    @Test
    fun `the channel being watched becomes its group's primary`() {
        val groups = group(listOf(Row("a", "BBC One HD"), Row("b", "BBC One FHD")), preferred = "b")
        assertEquals(listOf(listOf("b", "a")), groups, "the preferred copy leads")
    }

    @Test
    fun `order of first appearance is kept`() {
        val groups = group(listOf(Row("x", "ESPN"), Row("a", "BBC One"), Row("y", "ESPN HD"), Row("b", "BBC One SD")))
        assertEquals(listOf(listOf("x", "y"), listOf("a", "b")), groups, "groups sit where their first copy sat")
    }

    @Test
    fun `an empty name never matches`() {
        assertFalse(
            DuplicateChannelGrouping.sameChannel(
                DuplicateChannelGrouping.Candidate("a", "HD", null), DuplicateChannelGrouping.Candidate("b", "FHD", null),
            ),
            "names made only of quality tags carry no identity",
        )
    }

    @Test
    fun `pairwise check agrees with grouping`() {
        assertTrue(
            DuplicateChannelGrouping.sameChannel(
                DuplicateChannelGrouping.Candidate("a", "UK | Sky Sports 1 FHD", "skysp1.uk"),
                DuplicateChannelGrouping.Candidate("b", "Sky Sports 1", "skysp1.uk"),
            ),
            "same id with a prefixed name",
        )
    }
}
