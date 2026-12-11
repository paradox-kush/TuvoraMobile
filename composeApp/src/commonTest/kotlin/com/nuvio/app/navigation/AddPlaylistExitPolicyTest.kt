package com.nuvio.app.navigation

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** B290: Back out of an Add playlist flow opened on the IPTV tab returns to the IPTV tab. */
class AddPlaylistExitPolicyTest {
    @AfterTest
    fun reset() = SettingsPageRequest.clearOrigin()

    @Test
    fun `hub origin at the flow root returns to the hub`() {
        assertEquals(AddPlaylistExitPolicy.Exit.RETURN_TO_HUB, AddPlaylistExitPolicy.onExit(AddPlaylistOrigin.HUB, atFlowRoot = true))
    }

    @Test
    fun `hub origin past the root goes back one step first`() {
        assertEquals(AddPlaylistExitPolicy.Exit.POP_ONE, AddPlaylistExitPolicy.onExit(AddPlaylistOrigin.HUB, atFlowRoot = false))
    }

    @Test
    fun `settings origin always pops one`() {
        assertEquals(AddPlaylistExitPolicy.Exit.POP_ONE, AddPlaylistExitPolicy.onExit(AddPlaylistOrigin.SETTINGS, atFlowRoot = true))
        assertEquals(AddPlaylistExitPolicy.Exit.POP_ONE, AddPlaylistExitPolicy.onExit(AddPlaylistOrigin.SETTINGS, atFlowRoot = false))
    }

    @Test
    fun `the form stays in the flow with its setup preview and nothing else`() {
        assertTrue(AddPlaylistExitPolicy.stillInFlow("IptvAddPlaylist", "IptvAddPlaylist"))
        assertTrue(AddPlaylistExitPolicy.stillInFlow("IptvAddPlaylist", "IptvSetupPreview"))
        assertFalse(AddPlaylistExitPolicy.stillInFlow("IptvAddPlaylist", "Iptv"))
        assertFalse(AddPlaylistExitPolicy.stillInFlow("IptvAddPlaylist", "Root"))
        assertFalse(AddPlaylistExitPolicy.stillInFlow(null, "IptvAddPlaylist"))
    }

    @Test
    fun `a list opened from the hub covers the playlist pages`() {
        assertTrue(AddPlaylistExitPolicy.stillInFlow("Iptv", "IptvAddPlaylist"))
        assertFalse(AddPlaylistExitPolicy.stillInFlow("Iptv", "Integrations"))
    }

    @Test
    fun `a request from the hub makes Back at its page return to the hub`() {
        SettingsPageRequest.request("IptvAddPlaylist", AddPlaylistOrigin.HUB)
        assertEquals(AddPlaylistExitPolicy.Exit.RETURN_TO_HUB, SettingsPageRequest.exitFor("IptvAddPlaylist"))
        assertEquals(AddPlaylistExitPolicy.Exit.POP_ONE, SettingsPageRequest.exitFor("IptvSetupPreview"))
    }

    @Test
    fun `a request without an origin keeps Back inside Settings`() {
        SettingsPageRequest.request("IptvAddPlaylist")
        assertEquals(AddPlaylistExitPolicy.Exit.POP_ONE, SettingsPageRequest.exitFor("IptvAddPlaylist"))
    }

    @Test
    fun `leaving the flow clears the origin but the root page shown first does not`() {
        SettingsPageRequest.request("IptvAddPlaylist", AddPlaylistOrigin.HUB)
        SettingsPageRequest.onPageShown("Root")   // Settings mounts on its root before opening the page
        assertEquals(AddPlaylistExitPolicy.Exit.RETURN_TO_HUB, SettingsPageRequest.exitFor("IptvAddPlaylist"))
        SettingsPageRequest.onPageShown("IptvAddPlaylist")
        SettingsPageRequest.onPageShown("Integrations")
        assertEquals(AddPlaylistExitPolicy.Exit.POP_ONE, SettingsPageRequest.exitFor("IptvAddPlaylist"))
    }
}
