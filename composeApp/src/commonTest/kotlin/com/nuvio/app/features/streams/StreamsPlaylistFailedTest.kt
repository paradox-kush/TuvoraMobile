package com.nuvio.app.features.streams

import com.nuvio.app.features.home.HomeNoAddonsCard
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Support report 12-16 (iPhone/iPad, store build): the only source was a playlist whose catalog download
 * kept failing, and the Streams screen said "still loading" with no Retry. A failed playlist says so and
 * offers Retry (DR-46: a failure is never shown as empty or as loading).
 */
class StreamsPlaylistFailedTest {
    private fun failedPlaylist() = AddonStreamGroup(
        addonName = "Zenders",
        addonId = "xtream-match:z",
        streams = emptyList(),
        error = "Couldn't load this playlist.",
        iptvFailed = true,
    )

    @Test
    fun aFailedPlaylistIsTheEmptyReason() {
        assertEquals(StreamsEmptyStateReason.PlaylistFailed, listOf(failedPlaylist()).toEmptyStateReason(anyLoading = false))
    }

    @Test
    fun aFailedPlaylistBeatsAddonsThatAnsweredWithNothing() {
        val addon = AddonStreamGroup(addonName = "A", addonId = "a", streams = emptyList())
        assertEquals(StreamsEmptyStateReason.PlaylistFailed, listOf(addon, failedPlaylist()).toEmptyStateReason(anyLoading = false))
    }

    @Test
    fun aPlaylistStillLoadingElsewhereKeepsTheLoadingMessage() {
        val pending = AddonStreamGroup(addonName = "Other", addonId = "xtream-match:o", streams = emptyList(), iptvPending = true)
        assertEquals(StreamsEmptyStateReason.SourcesStillLoading, listOf(pending, failedPlaylist()).toEmptyStateReason(anyLoading = false))
    }

    @Test
    fun aFailedPlaylistOffersRetryWithItsOwnCopyOnEveryBuild() {
        assertTrue(NoLinkSourcePolicy.offersRetry(StreamsEmptyStateReason.PlaylistFailed))
        for (enabled in listOf(true, false)) {
            assertEquals(
                StreamsEmptyCopy.PlaylistFailed,
                StreamsEmptyCopyPolicy.copy(StreamsEmptyStateReason.PlaylistFailed, enabled, HomeNoAddonsCard.None),
                "addonStreamSourcesEnabled=$enabled",
            )
        }
    }
}
