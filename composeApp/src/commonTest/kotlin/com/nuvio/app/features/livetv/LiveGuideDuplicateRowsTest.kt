package com.nuvio.app.features.livetv

import com.nuvio.app.features.iptv.DuplicateChannelGrouping
import com.nuvio.app.features.iptv.XtreamChannel
import kotlin.test.Test
import kotlin.test.assertEquals

/** F1 in the guide's channel column. kotlin.test argument order: assertEquals(expected, actual, message). */
class LiveGuideDuplicateRowsTest {

    private fun row(id: String, name: String, guide: String? = null) =
        LiveGuideChannel(contentId = id, name = name, logo = null, streamId = 0, categoryId = "1", guideId = guide)

    private fun lineup(streamId: Int, name: String, guide: String?) = XtreamChannel(
        streamId = streamId, name = name, logo = null, epgChannelId = guide, categoryId = "1", hasArchive = false, streamUrl = "",
    )

    @Test
    fun `copies collapse into one row that carries the others`() {
        val rows = LiveTvData.groupDuplicates(
            listOf(row("a", "BBC One HD", "bbc1.uk"), row("b", "ITV"), row("c", "BBC One FHD", "bbc1.uk")),
            preferredContentId = null,
        )
        assertEquals(listOf("a", "b"), rows.map { it.contentId }, "one row per channel in the original order")
        assertEquals(listOf("c"), rows.first().alternates.map { it.contentId }, "the FHD copy rides on the HD row")
    }

    @Test
    fun `the channel being watched keeps its row`() {
        val rows = LiveTvData.groupDuplicates(listOf(row("a", "BBC One HD"), row("c", "BBC One FHD")), preferredContentId = "c")
        assertEquals("c", rows.single().contentId, "the watched copy is the row so the guide highlights it")
    }

    @Test
    fun `other playlists contribute only real matches`() {
        val target = DuplicateChannelGrouping.Candidate("p1:1", "BBC One HD", "bbc1.uk")
        val matches = LiveTvData.matchingCopies(
            target,
            listOf(
                lineup(1, "UK: BBC ONE", "BBC1.UK"),
                lineup(2, "BBC One Scotland", "bbc1.uk"),
                lineup(3, "BBC Two", "bbc2.uk"),
                lineup(4, "BBC One", null),
            ),
        )
        assertEquals(listOf(1, 4), matches.map { it.streamId }, "prefixed copy and id-less same name; never the regional feed")
    }
}
