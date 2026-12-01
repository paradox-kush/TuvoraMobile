package com.nuvio.app.features.streams

import com.nuvio.app.features.home.HomeNoAddonsCard
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class StreamsEmptyCopyPolicyTest {
    private fun copy(reason: StreamsEmptyStateReason?, enabled: Boolean, card: HomeNoAddonsCard = HomeNoAddonsCard.None) =
        StreamsEmptyCopyPolicy.copy(reason, enabled, card)

    @Test
    fun `store build no streams found does not blame installed addons`() {
        for (reason in listOf(StreamsEmptyStateReason.NoStreamsFound, null)) {
            val key = copy(reason, enabled = false)
            assertEquals(StreamsEmptyCopy.NoStreamsStoreBuild, key, "reason=$reason")
            assertNotEquals(StreamsEmptyCopy.NoStreamsFromAddons, key, "reason=$reason")
        }
    }

    @Test
    fun `store build no compatible addons says add-on streams are unavailable`() {
        assertEquals(
            StreamsEmptyCopy.PlaybackUnavailableStoreBuild,
            copy(StreamsEmptyStateReason.NoCompatibleAddons, enabled = false),
            "store + NoCompatibleAddons",
        )
    }

    @Test
    fun `full build keeps the add-on copy for every reason`() {
        assertEquals(StreamsEmptyCopy.NoStreamsFromAddons, copy(StreamsEmptyStateReason.NoStreamsFound, true), "NoStreamsFound")
        assertEquals(StreamsEmptyCopy.NoStreamsFromAddons, copy(null, true), "null")
        assertEquals(StreamsEmptyCopy.PlaybackUnavailableAddons, copy(StreamsEmptyStateReason.NoCompatibleAddons, true), "NoCompatibleAddons")
    }

    @Test
    fun `other reasons are identical on store and full builds`() {
        val expected = mapOf(
            StreamsEmptyStateReason.SourcesStillLoading to StreamsEmptyCopy.SourcesLoading,
            StreamsEmptyStateReason.StreamFetchFailed to StreamsEmptyCopy.LoadFailed,
            StreamsEmptyStateReason.ProviderSourceUnavailable to StreamsEmptyCopy.ProviderSourceUnavailable,
        )
        for ((reason, key) in expected) {
            assertEquals(key, copy(reason, enabled = true), "full $reason")
            assertEquals(key, copy(reason, enabled = false), "store $reason")
        }
    }

    @Test
    fun `no addons installed follows the home card on both build kinds`() {
        val expected = mapOf(
            HomeNoAddonsCard.NoActiveAddons to StreamsEmptyCopy.NoActiveAddons,
            HomeNoAddonsCard.AddIptvPlaylist to StreamsEmptyCopy.AddIptvPlaylist,
            HomeNoAddonsCard.None to StreamsEmptyCopy.NoPlaylistMatch,
        )
        for ((card, key) in expected) {
            for (enabled in listOf(true, false)) {
                assertEquals(key, copy(StreamsEmptyStateReason.NoAddonsInstalled, enabled, card), "card=$card enabled=$enabled")
            }
        }
    }

    @Test
    fun `every reason maps to some copy on both build kinds`() {
        for (reason in StreamsEmptyStateReason.entries + listOf(null)) {
            for (enabled in listOf(true, false)) copy(reason, enabled)
        }
    }
}
