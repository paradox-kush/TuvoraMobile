package com.nuvio.app.features.livetv

import com.nuvio.app.features.iptv.BoundedLoad
import com.nuvio.app.features.iptv.LoadStatus
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class GuideShowSearchControllerTest {
    private val group = GuideProgrammeSearchPolicy.Group("news", "News", emptyList())

    @BeforeTest fun setUp() = BoundedLoad.resetReportsForTests()

    @Test
    fun `a query too short to search never reads the store`() = runTest {
        val asked = mutableListOf<String>()
        val c = GuideShowSearchController(backgroundScope, { asked += it; listOf(group) })
        c.onQuery("n")
        advanceTimeBy(1_000); runCurrent()
        assertEquals(LoadStatus.Idle, c.state.value.status)
        assertTrue(asked.isEmpty())
    }

    @Test
    fun `typing searches once for the settled query`() = runTest {
        val asked = mutableListOf<String>()
        val c = GuideShowSearchController(backgroundScope, { asked += it; listOf(group) })
        c.onQuery("ne"); advanceTimeBy(100)
        c.onQuery("new"); advanceTimeBy(100)
        c.onQuery("news"); advanceTimeBy(1_000); runCurrent()
        assertEquals(listOf("news"), asked)
        assertEquals(LoadStatus.Loaded, c.state.value.status)
        assertEquals(listOf(group), c.state.value.groups)
    }

    @Test
    fun `a store that cannot be read is Failed and not empty and Retry asks again`() = runTest {
        var calls = 0
        val c = GuideShowSearchController(backgroundScope, { calls++; error("store unreadable") })
        c.onQuery("news"); advanceTimeBy(1_000); runCurrent()
        assertIs<LoadStatus.Failed>(c.state.value.status)
        c.retry(); advanceTimeBy(1_000); runCurrent()
        assertEquals(2, calls)
    }

    @Test
    fun `no airings is Empty`() = runTest {
        val c = GuideShowSearchController(backgroundScope, { emptyList() })
        c.onQuery("news"); advanceTimeBy(1_000); runCurrent()
        assertEquals(LoadStatus.Empty, c.state.value.status)
    }

    @Test
    fun `a refresh keeps the shown shows until the new answer lands`() = runTest {
        val c = GuideShowSearchController(backgroundScope, { listOf(group) })
        c.onQuery("news"); advanceTimeBy(1_000); runCurrent()
        c.refresh()
        assertIs<LoadStatus.Loading>(c.state.value.status)
        assertEquals(listOf(group), c.state.value.groups)
    }
}

class GuideSearchTabTest {
    @Test
    fun `channels show first when a channel name matches and shows otherwise`() {
        assertEquals(GuideSearchTab.CHANNELS, defaultGuideSearchTab(channelMatches = 2))
        assertEquals(GuideSearchTab.SHOWS, defaultGuideSearchTab(channelMatches = 0))
    }
}
