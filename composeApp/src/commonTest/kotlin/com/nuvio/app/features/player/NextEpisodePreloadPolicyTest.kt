package com.nuvio.app.features.player

import com.nuvio.app.core.contracts.OwnSourcePolicy
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Twin of NuvioTV `NextEpisodePreloadPolicyTest` (same five inputs, same answers). */
class NextEpisodePreloadPolicyTest {
    private fun registerIptvIds() {
        runCatching { OwnSourcePolicy.registerContentIdPredicate("test-preload-iptv") { it.startsWith("xtream:") } }
    }

    private fun may(
        nextVideoId: String? = "tt0903747:1:2",
        currentVideoId: String? = "tt0903747:1:1",
        parentMetaId: String? = "tt0903747",
        isCatchUp: Boolean = false,
        singleUseLink: Boolean = false,
    ) = NextEpisodePreloadPolicy.mayPreload(nextVideoId, currentVideoId, parentMetaId, isCatchUp, singleUseLink)

    @Test
    fun an_addon_episode_is_preloaded() {
        registerIptvIds()
        assertTrue(may())
    }

    @Test
    fun an_iptv_episode_is_never_preloaded() {
        registerIptvIds()
        assertFalse(may(nextVideoId = "xtream:acc:series:42:1:2", parentMetaId = "xtream:acc:series:42"))
        assertFalse(may(parentMetaId = "xtream:acc:series:42"))
    }

    @Test
    fun an_iptv_episode_playing_now_is_never_preloaded() {
        registerIptvIds()
        assertFalse(may(currentVideoId = "xtream:acc:series:42:1:1"))
    }

    @Test
    fun catch_up_and_single_use_links_are_never_preloaded() {
        registerIptvIds()
        assertFalse(may(isCatchUp = true), "catch-up")
        assertFalse(may(singleUseLink = true), "single-use")
    }

    @Test
    fun a_missing_episode_id_is_not_preloaded() {
        assertFalse(may(nextVideoId = null))
        assertFalse(may(nextVideoId = " "))
    }
}
