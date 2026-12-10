package com.nuvio.app.features.addons

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppUserAgentPolicyTest {
    private val noPanels: (String) -> Boolean = { false }

    @Test
    fun an_addon_request_without_an_agent_names_the_app() {
        assertTrue(AppUserAgentPolicy.shouldNameApp(null, "addon.example.com", "/manifest.json", noPanels))
    }

    @Test
    fun a_request_that_sets_its_own_agent_keeps_it() {
        assertFalse(AppUserAgentPolicy.shouldNameApp("VLC/3.0.20", "addon.example.com", "/manifest.json", noPanels))
    }

    @Test
    fun a_saved_iptv_panel_host_is_never_given_the_app_agent() {
        val panels: (String) -> Boolean = { it == "panel.example.net" }
        assertFalse(AppUserAgentPolicy.shouldNameApp(null, "panel.example.net", "/live/a/b/1.ts", panels))
    }

    @Test
    fun panel_api_paths_keep_their_old_agent_before_any_account_is_saved() {
        listOf("/player_api.php", "/get.php", "/xmltv.php", "/portal.php", "/stalker_portal/server/load.php", "/c/")
            .forEach { path -> assertFalse(AppUserAgentPolicy.shouldNameApp(null, "new.example.net", path, noPanels), path) }
    }

    @Test
    fun the_app_agent_says_tuvora() {
        assertEquals("Tuvora/1.26.0", AppUserAgentPolicy.appUserAgent("1.26.0"))
        assertEquals("Tuvora/dev", AppUserAgentPolicy.appUserAgent(""))
    }
}
