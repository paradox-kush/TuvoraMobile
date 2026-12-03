package com.nuvio.app.features.streams

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** F38: add-ons that answer with no playable links are hidden but named, and auto-play never starts on one. */
class NoLinkSourcePolicyTest {

    private val placeholderAnswer = """
        {"streams":[{"name":"StreamFusion","title":"No links available","behaviorHints":{"notWebReady":true}}]}
    """.trimIndent()

    private val emptyAnswer = """{"streams":[]}"""

    private val playableAnswer = """
        {"streams":[{"name":"Addon 1080p","title":"Movie.2024.1080p","url":"https://cdn.test/movie.mkv"}]}
    """.trimIndent()

    @Test
    fun `placeholder entry with nothing to play is dropped and its text kept as the lane note`() {
        val group = StreamParser.parseGroup(placeholderAnswer, addonName = "StreamFusion", addonId = "addon:sf")

        assertTrue(group.streams.isEmpty())
        assertEquals("No links available", group.noLinkNote)
        assertTrue(NoLinkSourcePolicy.isNoLinkLane(group))
    }

    @Test
    fun `empty answer is a no-link lane without a note`() {
        val group = StreamParser.parseGroup(emptyAnswer, addonName = "Wastream", addonId = "addon:wa")

        assertTrue(NoLinkSourcePolicy.isNoLinkLane(group))
        assertNull(group.noLinkNote)
    }

    @Test
    fun `a playable answer keeps no placeholder note even when it also sent a placeholder`() {
        val mixed = """
            {"streams":[{"title":"No links on provider B"},{"name":"A","url":"https://cdn.test/a.mkv"}]}
        """.trimIndent()
        val group = StreamParser.parseGroup(mixed, addonName = "Mixed", addonId = "addon:mx")

        assertEquals(1, group.streams.size)
        assertNull(group.noLinkNote)
        assertFalse(NoLinkSourcePolicy.isNoLinkLane(group))
    }

    @Test
    fun `failed request is never counted as no links`() {
        val failed = AddonStreamGroup("Down", "addon:down", emptyList(), isLoading = false, error = "timeout")

        assertFalse(NoLinkSourcePolicy.isNoLinkLane(failed))
        assertTrue(NoLinkSourcePolicy.noLinkSources(listOf(failed)).isEmpty())
        assertEquals(listOf(failed), NoLinkSourcePolicy.visibleGroups(listOf(failed)))
    }

    @Test
    fun `still loading and pending IPTV lanes are not no-link lanes`() {
        val loading = AddonStreamGroup("Slow", "addon:slow", emptyList(), isLoading = true)
        val iptv = AddonStreamGroup("Playlist", "iptv:1", emptyList(), isLoading = false, iptvPending = true)

        assertFalse(NoLinkSourcePolicy.isNoLinkLane(loading))
        assertFalse(NoLinkSourcePolicy.isNoLinkLane(iptv))
    }

    @Test
    fun `no-link lanes are hidden from the list but named in order`() {
        val sf = StreamParser.parseGroup(placeholderAnswer, addonName = "StreamFusion", addonId = "addon:sf")
        val good = StreamParser.parseGroup(playableAnswer, addonName = "Good", addonId = "addon:good")
        val wa = StreamParser.parseGroup(emptyAnswer, addonName = "Wastream", addonId = "addon:wa")
        val groups = listOf(sf, good, wa)

        assertEquals(listOf(good), NoLinkSourcePolicy.visibleGroups(groups))
        assertEquals(
            listOf(NoLinkSource("StreamFusion", "No links available"), NoLinkSource("Wastream", null)),
            NoLinkSourcePolicy.noLinkSources(groups),
        )
    }

    @Test
    fun `auto-play first stream never starts on a no-link add-on`() {
        val sf = StreamParser.parseGroup(placeholderAnswer, addonName = "StreamFusion", addonId = "addon:sf")
        val good = StreamParser.parseGroup(playableAnswer, addonName = "Good", addonId = "addon:good")
        // StreamFusion is first in the user's add-on order.
        val streams = listOf(sf, good).flatMap { it.streams }

        val picked = StreamAutoPlaySelector.selectAutoPlayStream(
            streams = streams,
            mode = StreamAutoPlayMode.FIRST_STREAM,
            regexPattern = "",
            source = StreamAutoPlaySource.ALL_SOURCES,
            installedAddonNames = setOf("StreamFusion", "Good"),
            selectedAddons = emptySet(),
            selectedPlugins = emptySet(),
        )

        assertEquals("Good", picked?.addonName)
    }

    @Test
    fun `auto-play has nothing to start when every add-on had no links`() {
        val streams = listOf(
            StreamParser.parseGroup(placeholderAnswer, addonName = "StreamFusion", addonId = "addon:sf"),
            StreamParser.parseGroup(emptyAnswer, addonName = "Wastream", addonId = "addon:wa"),
        ).flatMap { it.streams }

        val picked = StreamAutoPlaySelector.selectAutoPlayStream(
            streams = streams,
            mode = StreamAutoPlayMode.REGEX_MATCH,
            regexPattern = ".*",
            source = StreamAutoPlaySource.ALL_SOURCES,
            installedAddonNames = setOf("StreamFusion", "Wastream"),
            selectedAddons = emptySet(),
            selectedPlugins = emptySet(),
        )

        assertNull(picked)
    }

    @Test
    fun `all no-link lanes end as no streams found with Retry`() {
        val groups = listOf(
            StreamParser.parseGroup(placeholderAnswer, addonName = "StreamFusion", addonId = "addon:sf"),
            StreamParser.parseGroup(emptyAnswer, addonName = "Wastream", addonId = "addon:wa"),
        )
        val reason = groups.toEmptyStateReason(anyLoading = false)

        assertEquals(StreamsEmptyStateReason.NoStreamsFound, reason)
        assertTrue(NoLinkSourcePolicy.offersRetry(reason))
    }

    @Test
    fun `retry is not offered when there is nothing to ask again`() {
        assertFalse(NoLinkSourcePolicy.offersRetry(StreamsEmptyStateReason.NoAddonsInstalled))
        assertFalse(NoLinkSourcePolicy.offersRetry(StreamsEmptyStateReason.NoCompatibleAddons))
        assertFalse(NoLinkSourcePolicy.offersRetry(StreamsEmptyStateReason.SourcesStillLoading))
        assertTrue(NoLinkSourcePolicy.offersRetry(StreamsEmptyStateReason.StreamFetchFailed))
    }

    @Test
    fun `note is one line and prefers title and is capped`() {
        assertEquals("No links available", NoLinkSourcePolicy.noteOf("SF", "No links\n available", null))
        assertEquals("from description", NoLinkSourcePolicy.noteOf("SF", " ", "from description"))
        assertEquals("SF", NoLinkSourcePolicy.noteOf("SF", null, null))
        assertNull(NoLinkSourcePolicy.noteOf(null, "", null))
        val long = NoLinkSourcePolicy.noteOf(null, "x".repeat(500), null)!!
        assertEquals(NoLinkSourcePolicy.MAX_NOTE_LENGTH, long.length)
    }

    @Test
    fun `placeholder detection reads structure only`() {
        assertTrue(NoLinkSourcePolicy.isPlaceholder(null, " ", "", null, hasClientResolve = false))
        assertFalse(NoLinkSourcePolicy.isPlaceholder(null, "abc", null, null, hasClientResolve = false))
        assertFalse(NoLinkSourcePolicy.isPlaceholder(null, null, null, null, hasClientResolve = true))
        assertFalse(NoLinkSourcePolicy.isPlaceholder("https://x.test/a.mkv", null, null, null, hasClientResolve = false))
    }
}
