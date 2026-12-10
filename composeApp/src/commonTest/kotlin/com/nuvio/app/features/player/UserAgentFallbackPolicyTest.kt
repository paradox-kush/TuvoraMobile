package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UserAgentFallbackPolicyTest {
    private val browser = "Mozilla/5.0 (Linux; Android 14) Chrome/120"
    private val noPanel: (String) -> Boolean = { false }
    private val noServer: (String) -> Boolean = { false }

    private fun allowed(
        host: String? = "cdn.example.com",
        singleUse: Boolean = false,
        dns: Boolean = false,
        credentials: Boolean = false,
        isPanelHost: (String) -> Boolean = noPanel,
        isMediaServerHost: (String) -> Boolean = noServer,
    ) = UserAgentFallbackPolicy.allowed(host, singleUse, dns, credentials, isPanelHost, isMediaServerHost)

    @Test
    fun fallbackAgentNamesTuvora() {
        assertEquals("TuvoraPlayer/1.0", UserAgentFallbackPolicy.FALLBACK_USER_AGENT)
        assertFalse(UserAgentFallbackPolicy.isBrowserUserAgent(UserAgentFallbackPolicy.FALLBACK_USER_AGENT))
    }

    @Test
    fun plainAddonStreamMayRetry() {
        assertTrue(allowed())
    }

    @Test
    fun iptvPanelHostNeverRetries() {
        assertFalse(allowed(host = "Panel.Example.NET.", isPanelHost = { it == "panel.example.net" }))
    }

    @Test
    fun singleUseLinkNeverRetries() {
        assertFalse(allowed(singleUse = true))
    }

    @Test
    fun playlistDnsNeverRetries() {
        assertFalse(allowed(dns = true))
        assertTrue(UserAgentFallbackPolicy.playlistDnsInUse(mapOf("host" to "panel.example.net")))
        assertFalse(UserAgentFallbackPolicy.playlistDnsInUse(mapOf("Referer" to "x")))
    }

    @Test
    fun signedInMediaServerNeverRetries() {
        assertFalse(allowed(host = "jellyfin.local", isMediaServerHost = { it == "jellyfin.local" }))
        assertFalse(allowed(credentials = true))
        assertTrue(UserAgentFallbackPolicy.carriesCredentials(mapOf("X-Emby-Token" to "t")))
        assertTrue(UserAgentFallbackPolicy.carriesCredentials(mapOf("Authorization" to "Bearer t")))
        assertFalse(UserAgentFallbackPolicy.carriesCredentials(mapOf("User-Agent" to browser)))
    }

    @Test
    fun unknownHostDecidesOnRequestFactsOnly() {
        assertTrue(allowed(host = null))
        assertFalse(allowed(host = null, singleUse = true))
        assertFalse(allowed(host = "  "))
    }

    @Test
    fun retriesOnceOnlyForRejectedBrowserAgent() {
        assertTrue(UserAgentFallbackPolicy.shouldRetry(403, browser, alreadyRetried = false))
        assertTrue(UserAgentFallbackPolicy.shouldRetry(428, browser, alreadyRetried = false))
        assertFalse(UserAgentFallbackPolicy.shouldRetry(403, browser, alreadyRetried = true))
        assertFalse(UserAgentFallbackPolicy.shouldRetry(404, browser, alreadyRetried = false))
        assertFalse(UserAgentFallbackPolicy.shouldRetry(null, browser, alreadyRetried = false))
        assertFalse(UserAgentFallbackPolicy.shouldRetry(403, "VLC/3.0", alreadyRetried = false))
    }
}
