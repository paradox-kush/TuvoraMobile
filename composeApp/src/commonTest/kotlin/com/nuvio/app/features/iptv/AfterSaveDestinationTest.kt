package com.nuvio.app.features.iptv

import com.nuvio.app.features.settings.SettingsPage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AfterSaveDestinationTest {
    @Test
    fun `an added playlist lands on its Live TV`() {
        assertEquals(AfterSaveDestination.LiveTv("p2"), AfterSaveDestination.forSave(editing = false, addedAccountId = "p2"))
    }

    @Test
    fun `an edit returns to the list`() {
        assertEquals(AfterSaveDestination.BackToList, AfterSaveDestination.forSave(editing = true, addedAccountId = null))
        assertEquals(AfterSaveDestination.BackToList, AfterSaveDestination.forSave(editing = true, addedAccountId = "p1"))
    }

    @Test
    fun `an add with no new id returns to the list`() {
        assertEquals(AfterSaveDestination.BackToList, AfterSaveDestination.forSave(editing = false, addedAccountId = null))
    }

    @Test
    fun `the added id is the one that was not there before`() {
        assertEquals("p2", AfterSaveDestination.addedId(setOf("p1"), listOf("p1", "p2")))
        assertNull(AfterSaveDestination.addedId(setOf("p1"), listOf("p1")))
    }

    @Test
    fun `finishing an add pops the form then opens that playlist's Live TV`() {
        val stack = mutableListOf(SettingsPage.Root, SettingsPage.Iptv, SettingsPage.IptvAddPlaylist)
        val live = mutableListOf<String>()
        val nav = IptvSettingsNavigation(open = { stack.add(it) }, back = { stack.removeAt(stack.lastIndex) }, openLiveTv = { live.add(it) })

        nav.playlistFormDone(AfterSaveDestination.LiveTv("p2"))

        assertEquals(listOf(SettingsPage.Root, SettingsPage.Iptv), stack, "form popped")
        assertEquals(listOf("p2"), live, "Live TV of the new playlist")
    }

    @Test
    fun `finishing an edit only pops the form`() {
        val stack = mutableListOf(SettingsPage.Root, SettingsPage.Iptv, SettingsPage.IptvAddPlaylist)
        val live = mutableListOf<String>()
        val nav = IptvSettingsNavigation(open = { stack.add(it) }, back = { stack.removeAt(stack.lastIndex) }, openLiveTv = { live.add(it) })

        nav.playlistFormDone(AfterSaveDestination.BackToList)

        assertEquals(listOf(SettingsPage.Root, SettingsPage.Iptv), stack)
        assertEquals(emptyList(), live, "no Live TV jump")
    }

    @Test
    fun `a redeemed setup code lands on the new playlist's Live TV`() {
        val live = mutableListOf<String>()
        var pops = 0
        val nav = IptvSettingsNavigation(open = {}, back = { pops++ }, openLiveTv = { live.add(it) })

        nav.setupDone(SetupCompletionPlan(pops = 2, openDetailsKey = "p3"))

        assertEquals(2, pops)
        assertEquals(listOf("p3"), live)
    }
}
