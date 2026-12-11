package com.tuvora.tvos.screens

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** B290 on Apple TV: Menu out of the add flow opened from the IPTV tab returns to the IPTV tab. */
class TvAddPlaylistExitTest {
    @Test
    fun `the first screen of a hub-opened flow returns to the hub`() {
        assertTrue(TvAddPlaylistExit.returnsToHub(fromHub = true, atFlowRoot = true))
    }

    @Test
    fun `a later step or a Settings-opened flow does not`() {
        assertFalse(TvAddPlaylistExit.returnsToHub(fromHub = true, atFlowRoot = false))
        assertFalse(TvAddPlaylistExit.returnsToHub(fromHub = false, atFlowRoot = true))
    }
}
