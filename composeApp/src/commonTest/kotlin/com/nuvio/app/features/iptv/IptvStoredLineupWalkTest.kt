package com.nuvio.app.features.iptv

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The stored lineup is walked a page at a time (keyset on the stream id), so it never exists in heap as one list;
 * divider rows are skipped but still advance the keyset. The SQLite side is covered by the host test
 * IptvStoredLineupDbTest.
 */
class IptvStoredLineupWalkTest {

    private fun ch(sid: Int, name: String = "Channel $sid") = XtreamChannel(
        streamId = sid, name = name, logo = null, epgChannelId = null, categoryId = null, hasArchive = false, streamUrl = "",
    )

    @Test
    fun `a lineup larger than a page is read page by page and every channel reaches the sink once`() = runBlocking {
        val total = IptvStoredLineup.PAGE_SIZE * 2 + 7
        val stored = (1..total).map { ch(it) }
        val asked = ArrayList<Long>()
        val seen = ArrayList<Int>()

        val delivered = IptvStoredLineup.walk({ after, limit ->
            asked += after
            stored.filter { it.streamId > after }.take(limit)
        }) { seen += it.streamId }

        assertEquals(total, delivered, "count")
        assertEquals(stored.map { it.streamId }, seen, "each channel once, in keyset order")
        assertEquals(3, asked.size, "three pages")
        assertEquals(IptvStoredLineup.PAGE_SIZE.toLong(), asked[1], "the second page starts after the first page's last sid")
    }

    @Test
    fun `divider rows are skipped but still advance the keyset`() = runBlocking {
        val stored = listOf(ch(1, "BBC One"), ch(2, "==== UK ===="), ch(3, "ITV"))
        val seen = ArrayList<String>()

        val delivered = IptvStoredLineup.walk({ after, limit -> stored.filter { it.streamId > after }.take(limit) }) { seen += it.name }

        assertEquals(2, delivered, "channels delivered")
        assertEquals(listOf("BBC One", "ITV"), seen, "divider dropped and order kept")
    }

    @Test
    fun `an empty stored lineup is zero channels after one read`() = runBlocking {
        var reads = 0
        val delivered = IptvStoredLineup.walk({ _, _ -> reads++; emptyList() }) { }
        assertEquals(0, delivered, "empty")
        assertEquals(1, reads, "one read")
    }
}
