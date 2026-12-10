package com.nuvio.app.features.player

import com.nuvio.app.core.contracts.OwnSourcePolicy
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NextEpisodePreloadPolicyTest {
    private fun registerIptvIds() {
        runCatching { OwnSourcePolicy.registerContentIdPredicate("test-preload-iptv") { it.startsWith("xtream:") } }
    }

    @Test
    fun an_addon_episode_is_preloaded() {
        registerIptvIds()
        assertTrue(NextEpisodePreloadPolicy.mayPreload("tt0903747:1:2", "tt0903747"))
    }

    @Test
    fun an_iptv_episode_is_never_preloaded() {
        registerIptvIds()
        assertFalse(NextEpisodePreloadPolicy.mayPreload("xtream:acc:series:42:1:2", "xtream:acc:series:42"))
        assertFalse(NextEpisodePreloadPolicy.mayPreload("tt0903747:1:2", "xtream:acc:series:42"))
    }

    @Test
    fun a_missing_episode_id_is_not_preloaded() {
        assertFalse(NextEpisodePreloadPolicy.mayPreload(null, "tt0903747"))
        assertFalse(NextEpisodePreloadPolicy.mayPreload(" ", "tt0903747"))
    }
}
