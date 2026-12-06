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
    fun `a second account's lineup evicts the first when over the channel cap`() {
        val big = XtreamSearchIndex.LIVE_CACHE_MAX_CHANNELS * 3 / 4
        XtreamSearchIndex.seedChannelsForTest("acc1", lineup(big))
        XtreamSearchIndex.seedChannelsForTest("acc2", lineup(big))
        assertNull(XtreamSearchIndex.cachedChannelsForTest("acc1"), "first lineup must not be kept forever")
        assertNotNull(XtreamSearchIndex.cachedChannelsForTest("acc2"), "latest lineup survives")
    }
}
