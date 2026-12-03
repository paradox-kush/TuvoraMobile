package com.nuvio.app.features.iptv.overlay

import com.nuvio.app.features.iptv.overlay.ChannelOrderPolicy.Slot
import com.nuvio.app.features.iptv.overlay.IptvCategoryOverlayPolicy.TaggedCategory
import com.nuvio.app.features.iptv.overlay.IptvChannelOverlayPolicy.Tagged
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** F32 sort modes + F3 quick filters. Twin: NuvioTV ChannelOrderPolicyTest (JUnit argument order). */
class ChannelOrderPolicyTest {

    private data class Row(val id: String, val name: String, val fav: Boolean = false, val guide: Boolean = false, val archive: Boolean = false)

    // provider order: Zulu, alpha, Bravo 10, Bravo 2
    private val rows = listOf(
        Tagged("z", 0, Row("z", "Zulu")),
        Tagged("a", 1, Row("a", "alpha")),
        Tagged("b10", 2, Row("b10", "Bravo 10")),
        Tagged("b2", 3, Row("b2", "Bravo 2")),
    )

    private fun ids(sort: ChannelSortMode, overlay: Map<String, ChannelOverlay> = emptyMap()) =
        IptvChannelOverlayPolicy.displayed(rows, overlay, sort = sort, nameOf = { it.name }).map { it.id }

    @Test
    fun `alphabetical sorts case-insensitively with numbers by value`() {
        assertEquals(listOf("a", "b2", "b10", "z"), ids(ChannelSortMode.ALPHABETICAL))
    }

    @Test
    fun `alphabetical reads the renamed name`() {
        val overlay = mapOf("z" to ChannelOverlay(rename = "Aardvark"))
        assertEquals(listOf("z", "a", "b2", "b10"), ids(ChannelSortMode.ALPHABETICAL, overlay), "a rename sorts by the name the viewer sees")
    }

    @Test
    fun `playlist order ignores manual positions`() {
        val overlay = mapOf("b2" to ChannelOverlay(position = 0))
        assertEquals(listOf("z", "a", "b10", "b2"), ids(ChannelSortMode.PLAYLIST, overlay))
        assertEquals(listOf("b2", "z", "a", "b10"), ids(ChannelSortMode.CUSTOM, overlay), "custom applies the same position")
    }

    @Test
    fun `custom without edits is provider order - the pre-F32 default`() {
        assertEquals(listOf("z", "a", "b10", "b2"), ids(ChannelSortMode.CUSTOM))
        assertEquals(ChannelSortMode.CUSTOM, LiveListPrefs.DEFAULT.channelSort)
        assertEquals(ChannelSortMode.CUSTOM, LiveListPrefs.DEFAULT.categorySort)
    }

    @Test
    fun `pins lead in every mode in their own pin order`() {
        val overlay = mapOf(
            "z" to ChannelOverlay(pinned = true, position = 1),
            "b10" to ChannelOverlay(pinned = true, position = 0),
        )
        for (mode in ChannelSortMode.entries) {
            assertEquals(listOf("b10", "z"), ids(mode, overlay).take(2), "pins first in $mode")
        }
        assertEquals(listOf("b10", "z", "a", "b2"), ids(ChannelSortMode.ALPHABETICAL, overlay))
    }

    @Test
    fun `hidden rows stay hidden whatever the sort`() {
        val overlay = mapOf("a" to ChannelOverlay(hidden = true))
        assertEquals(listOf("b2", "b10", "z"), ids(ChannelSortMode.ALPHABETICAL, overlay))
    }

    @Test
    fun `alphabetical sorts within each category of the guide`() {
        val tagged = listOf(
            Tagged("c2", 0, Row("c2", "Zed") to "B"),
            Tagged("c1", 1, Row("c1", "Ant") to "B"),
            Tagged("d2", 2, Row("d2", "Yak") to "A"),
            Tagged("d1", 3, Row("d1", "Bee") to "A"),
        )
        val out = IptvChannelOverlayPolicy.displayedByCategory(
            tagged, emptyMap(), categoryOf = { it.second }, sort = ChannelSortMode.ALPHABETICAL, nameOf = { it.first.name },
        ).map { it.first.id }
        assertEquals(listOf("c1", "c2", "d1", "d2"), out, "categories keep their order; channels sort inside each")
    }

    @Test
    fun `category sort orders provider categories and keeps custom groups on top`() {
        val provider = listOf(
            TaggedCategory("k-news", 0, "1", "News"),
            TaggedCategory("k-ent", 1, "2", "entertainment"),
            TaggedCategory("k-sport", 2, "3", "Sport"),
        )
        val groups = listOf(CustomGroup("g", "live", null, "Mine", 0, listOf("x")))
        val az = IptvCategoryOverlayPolicy.displayed(provider, emptyMap(), groups, ChannelSortMode.ALPHABETICAL).map { it.name }
        assertEquals(listOf("Mine", "entertainment", "News", "Sport"), az)
        val custom = IptvCategoryOverlayPolicy.displayed(provider, mapOf("k-sport" to CategoryOverlay(position = 0)), groups).map { it.name }
        assertEquals(listOf("Mine", "Sport", "News", "entertainment"), custom)
    }

    @Test
    fun `compareNames ignores leading provider punctuation`() {
        assertTrue(ChannelOrderPolicy.compareNames("| ABC", "BBC") < 0)
        assertTrue(ChannelOrderPolicy.compareNames("Sky Sports 2", "Sky Sports 10") < 0)
        assertEquals(0, ChannelOrderPolicy.compareNames("ESPN", "espn"))
    }

    // ---- F3 quick filters ----------------------------------------------------------------------

    private val lineup = listOf(
        Row("1", "One", fav = true, guide = true),
        Row("2", "Two", guide = true, archive = true),
        Row("3", "Three", fav = true),
    )

    private fun filtered(filters: Set<ChannelQuickFilter>, guideKnown: Boolean = true) =
        ChannelOrderPolicy.filter(lineup, filters, { it.fav }, { it.guide }, { it.archive }, guideKnown).map { it.id }

    @Test
    fun `no filter keeps every row`() {
        assertEquals(listOf("1", "2", "3"), filtered(emptySet()))
    }

    @Test
    fun `filters combine with AND`() {
        assertEquals(listOf("1", "3"), filtered(setOf(ChannelQuickFilter.FAVOURITES)))
        assertEquals(listOf("1"), filtered(setOf(ChannelQuickFilter.FAVOURITES, ChannelQuickFilter.HAS_GUIDE)))
        assertEquals(listOf("2"), filtered(setOf(ChannelQuickFilter.CATCH_UP)))
    }

    @Test
    fun `has-guide is ignored when the playlist has no stored guide - unknown never empties the list`() {
        assertEquals(listOf("1", "2", "3"), filtered(setOf(ChannelQuickFilter.HAS_GUIDE), guideKnown = false))
        assertEquals(emptyList(), ChannelOrderPolicy.activeFilters(setOf(ChannelQuickFilter.HAS_GUIDE), guideKnown = false))
        assertEquals(
            listOf(ChannelQuickFilter.FAVOURITES),
            ChannelOrderPolicy.offeredFilters(guideKnown = false, anyCatchUp = false),
        )
    }

    @Test
    fun `keep rows survive the filter`() {
        val out = ChannelOrderPolicy.filter(lineup, setOf(ChannelQuickFilter.CATCH_UP), { it.fav }, { it.guide }, { it.archive }, true, keep = { it.id == "3" })
        assertEquals(listOf("2", "3"), out.map { it.id })
    }

    @Test
    fun `an empty result is reported as filtered only when filters are on`() {
        assertTrue(ChannelOrderPolicy.emptyBecauseFiltered(5, 0, listOf(ChannelQuickFilter.FAVOURITES)))
        assertTrue(!ChannelOrderPolicy.emptyBecauseFiltered(5, 0, emptyList()))
        assertTrue(!ChannelOrderPolicy.emptyBecauseFiltered(0, 0, listOf(ChannelQuickFilter.FAVOURITES)), "an empty lineup is not a filter problem")
    }

    // ---- custom move -----------------------------------------------------------------------------

    @Test
    fun `custom move swaps two neighbours keys - two writes not a renumber`() {
        val slots = listOf(Slot("p", 0, pinned = true), Slot("a", 10, false), Slot("b", 11, false), Slot("c", 12, false))
        assertEquals(mapOf("b" to 10, "a" to 11), ChannelOrderPolicy.customMove(slots, "b", -1))
        assertEquals(mapOf("b" to 12, "c" to 11), ChannelOrderPolicy.customMove(slots, "b", +1))
    }

    @Test
    fun `custom move never crosses a pin or an edge`() {
        val slots = listOf(Slot("p", 0, pinned = true), Slot("a", 10, false), Slot("b", 11, false))
        assertEquals(emptyMap(), ChannelOrderPolicy.customMove(slots, "a", -1), "a pinned neighbour")
        assertEquals(emptyMap(), ChannelOrderPolicy.customMove(slots, "b", +1), "the bottom edge")
        assertEquals(emptyMap(), ChannelOrderPolicy.customMove(slots, "p", +1), "pins move via PinnedChannelOrder")
    }

    @Test
    fun `custom move renumbers the run when keys tie`() {
        val slots = listOf(Slot("a", 5, false), Slot("b", 5, false), Slot("c", 7, false))
        assertEquals(mapOf("b" to 5, "a" to 6, "c" to 7), ChannelOrderPolicy.customMove(slots, "b", -1))
    }

    @Test
    fun `a custom move then sorts as asked`() {
        // b2 (provider idx 3) moves above b10 (provider idx 2) — keys swap and Custom honours them.
        val writes = ChannelOrderPolicy.customMove(
            listOf(Slot("z", 0, false), Slot("a", 1, false), Slot("b10", 2, false), Slot("b2", 3, false)), "b2", -1,
        )
        val overlay = writes.mapValues { ChannelOverlay(position = it.value) }
        assertEquals(listOf("z", "a", "b2", "b10"), ids(ChannelSortMode.CUSTOM, overlay))
    }

    // ---- synced value ----------------------------------------------------------------------------

    @Test
    fun `prefs round-trip through the synced value`() {
        val prefs = LiveListPrefs(ChannelSortMode.ALPHABETICAL, ChannelSortMode.PLAYLIST, setOf(ChannelQuickFilter.HAS_GUIDE, ChannelQuickFilter.FAVOURITES))
        val json = ChannelOrderPolicy.encode(prefs)
        assertEquals("""{"channels":"az","categories":"playlist","filters":["favourites","has_guide"]}""", json)
        assertEquals(prefs, ChannelOrderPolicy.decodeJson(json))
    }

    @Test
    fun `decode tolerates unknown and malformed values`() {
        assertEquals(LiveListPrefs.DEFAULT, ChannelOrderPolicy.decodeJson(null))
        assertEquals(LiveListPrefs.DEFAULT, ChannelOrderPolicy.decodeJson("not json"))
        assertEquals(
            LiveListPrefs(ChannelSortMode.CUSTOM, ChannelSortMode.ALPHABETICAL, setOf(ChannelQuickFilter.CATCH_UP)),
            ChannelOrderPolicy.decodeJson("""{"channels":"by_rating","categories":"az","filters":["catch_up","language"]}"""),
            "a newer build's mode reads as the default; an unknown filter is dropped",
        )
    }
}
