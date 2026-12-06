package com.nuvio.app.features.iptv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class XtreamHubGuideChipTest {
    @Test
    fun `guide chip is shown with a playlist and hidden without one`() {
        assertTrue(XtreamHubGuideChip.visible(1), "one playlist")
        assertFalse(XtreamHubGuideChip.visible(0), "no playlist")
    }

    @Test
    fun `guide opens on the most recent channel of the selected playlist`() {
        val other = XtreamItemRegistry.liveId("b", 9)
        val mine = XtreamItemRegistry.liveId("a", 2)
        val first = XtreamItemRegistry.liveId("a", 1)
        assertEquals(mine, XtreamHubGuideChip.channelToOpen("a", listOf(other, mine), listOf(first)))
    }

    @Test
    fun `guide falls back to the first loaded live channel`() {
        val first = XtreamItemRegistry.liveId("a", 1)
        assertEquals(first, XtreamHubGuideChip.channelToOpen("a", emptyList(), listOf(first)))
    }

    @Test
    fun `guide has no channel to open when none is known`() {
        assertNull(XtreamHubGuideChip.channelToOpen("a", listOf(XtreamItemRegistry.vodId("a", 3)), emptyList()))
    }
}
