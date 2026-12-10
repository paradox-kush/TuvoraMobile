package com.nuvio.app.features.addons

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Upstream 55cdc3931 names the app in add-on requests that set no User-Agent. Owner rule (sync 18): every
 * User-Agent the app sends says Tuvora, never Nuvio; a caller's own User-Agent (an IPTV playlist's) wins.
 */
class AddonUserAgentTest {

    @Test
    fun requests_without_a_user_agent_identify_as_tuvora() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("{}"))
            runBlocking { httpGetText(server.url("/manifest.json").toString()) }
            val agent = server.takeRequest().getHeader("User-Agent").orEmpty()
            assertTrue(agent.startsWith("Tuvora/"), agent)
            assertTrue(!agent.contains("Nuvio"), agent)
        }
    }

    @Test
    fun a_caller_user_agent_is_kept() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("{}"))
            runBlocking {
                httpGetTextWithHeaders(server.url("/get.php").toString(), mapOf("User-Agent" to "VLC/3.0.20"))
            }
            assertEquals("VLC/3.0.20", server.takeRequest().getHeader("User-Agent"))
        }
    }

    /** Sync 18 owner decision: an IPTV panel sees exactly what it saw before the sync, never the app's name. */
    @Test
    fun an_iptv_panel_login_is_not_given_the_app_agent() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("{}"))
            runBlocking { httpGetText(server.url("/player_api.php?username=u&password=p").toString()) }
            val agent = server.takeRequest().getHeader("User-Agent").orEmpty()
            assertTrue(!agent.startsWith("Tuvora/"), agent)
        }
    }
}
