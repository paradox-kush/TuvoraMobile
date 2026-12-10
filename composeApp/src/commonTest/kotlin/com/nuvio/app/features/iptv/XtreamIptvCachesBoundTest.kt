package com.nuvio.app.features.iptv

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class XtreamIptvCachesBoundTest {

    @AfterTest
    fun reset() {
        XtreamItemRegistry.resetForProfile()
        XtreamSearchIndex.resetForProfile()
    }

    private fun movie(n: Int) =
        XtreamItemRegistry.resolvedMovie("acc", XtreamMovie(streamId = n, name = "m$n", poster = null, categoryId = null, rating = null, streamUrl = "http://h/$n"))

    @Test
    fun `item registry is bounded and evicts the oldest`() {
        val total = XtreamItemRegistry.MAX_ITEMS + 25
        XtreamItemRegistry.registerAll((1..total).map(::movie))
        assertEquals(XtreamItemRegistry.MAX_ITEMS, XtreamItemRegistry.sizeForTest(), "registry stops growing at the cap")
        assertFalse(XtreamItemRegistry.holdsForTest(XtreamItemRegistry.vodId("acc", 1)), "oldest item evicted")
        assertTrue(XtreamItemRegistry.holdsForTest(XtreamItemRegistry.vodId("acc", total)), "newest item held")
    }

    @Test
    fun `reset for profile clears the item registry`() {
        XtreamItemRegistry.register(movie(1))
        XtreamItemRegistry.resetForProfile()
        assertEquals(0, XtreamItemRegistry.sizeForTest(), "trim clears")
    }

    private fun lineup(size: Int) = List(size) { XtreamChannel(streamId = it, name = "c$it", logo = null, epgChannelId = null, categoryId = null, hasArchive = false, streamUrl = "http://h/$it") }

    @Test
    fun `the guide holds one playlist's lineup - a second playlist replaces the first`() {
        IptvGuideLineup.seedForTest("acc1", lineup(10))
        IptvGuideLineup.seedForTest("acc2", lineup(10))
        assertNull(IptvGuideLineup.heldForTest("acc1"), "a playlist no longer guided is not kept")
        assertNotNull(IptvGuideLineup.heldForTest("acc2"), "the guided playlist's lineup is held")
    }

    @Test
    fun `reset for profile drops the guide's held lineup`() {
        IptvGuideLineup.seedForTest("acc1", lineup(10))
        XtreamSearchIndex.resetForProfile()
        assertNull(IptvGuideLineup.heldForTest("acc1"), "profile switch / playlist edit drops it")
    }
}
