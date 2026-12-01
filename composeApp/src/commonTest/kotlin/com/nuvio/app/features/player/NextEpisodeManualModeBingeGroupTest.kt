package com.nuvio.app.features.player

import com.nuvio.app.features.streams.AddonStreamGroup
import com.nuvio.app.features.streams.StreamAutoPlayMode
import com.nuvio.app.features.streams.StreamAutoPlaySelector
import com.nuvio.app.features.streams.StreamAutoPlaySource
import com.nuvio.app.features.streams.StreamBehaviorHints
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamsUiState
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Upstream's manual-mode next-episode selection (restored by drift decision B, 2026-12): with the source mode left on
 * MANUAL, the next episode is auto-picked as FIRST_STREAM over all sources, preferring the playing stream's binge
 * group; with "fall back to another source" off it takes only the binge group. These cases drive the coordinator with
 * the exact selector arguments launchPlayerNextEpisodeAutoPlay builds for that mode.
 */
class NextEpisodeManualModeBingeGroupTest {

    @Test
    fun `fallback off takes the binge group stream once it arrives`() {
        val other = stream("Fast", "other")
        val sameGroup = stream("Slow", "current")
        val coordinator = manualModeCoordinator(bingeGroupOnly = true)

        assertEquals(
            NextEpisodeStreamSelectionDecision.Waiting,
            coordinator.onSelectionDelayElapsed(state(listOf(other), stillLoading = true)),
            "fallback off must not take a stream from another binge group",
        )
        assertEquals(
            NextEpisodeStreamSelectionDecision.Selected(sameGroup),
            coordinator.onStreamsChanged(state(listOf(other, sameGroup), stillLoading = false)),
        )
    }

    @Test
    fun `fallback off with no binge group match ends in the picker`() {
        val coordinator = manualModeCoordinator(bingeGroupOnly = true)

        assertEquals(
            NextEpisodeStreamSelectionDecision.ManualSelection,
            coordinator.onStreamsChanged(state(listOf(stream("Fast", "other")), stillLoading = false)),
        )
    }

    @Test
    fun `fallback on prefers the binge group and otherwise takes the first stream`() {
        val other = stream("Fast", "other")
        val sameGroup = stream("Slow", "current")

        assertEquals(
            NextEpisodeStreamSelectionDecision.Selected(sameGroup),
            manualModeCoordinator(bingeGroupOnly = false)
                .onStreamsChanged(state(listOf(other, sameGroup), stillLoading = false)),
        )
        assertEquals(
            NextEpisodeStreamSelectionDecision.Selected(other),
            manualModeCoordinator(bingeGroupOnly = false)
                .onStreamsChanged(state(listOf(other), stillLoading = false)),
        )
    }

    @Test
    fun `before the delay only the binge group is taken while sources are still answering`() {
        val other = stream("Fast", "other")
        val coordinator = manualModeCoordinator(bingeGroupOnly = false)

        assertEquals(
            NextEpisodeStreamSelectionDecision.Waiting,
            coordinator.onStreamsChanged(state(listOf(other), stillLoading = true)),
        )
        assertEquals(
            NextEpisodeStreamSelectionDecision.Selected(other),
            coordinator.onSelectionDelayElapsed(state(listOf(other), stillLoading = true)),
        )
    }

    private fun manualModeCoordinator(bingeGroupOnly: Boolean): NextEpisodeStreamSelectionCoordinator {
        fun select(streams: List<StreamItem>, onlyBingeGroup: Boolean): StreamItem? =
            StreamAutoPlaySelector.selectAutoPlayStream(
                streams = streams,
                mode = StreamAutoPlayMode.FIRST_STREAM,
                regexPattern = "",
                source = StreamAutoPlaySource.ALL_SOURCES,
                installedAddonNames = setOf("Fast", "Slow"),
                selectedAddons = emptySet(),
                selectedPlugins = emptySet(),
                preferredBingeGroup = "current",
                preferBingeGroupInSelection = true,
                bingeGroupOnly = onlyBingeGroup,
            )
        return NextEpisodeStreamSelectionCoordinator(
            selectAfterDelay = { select(it, bingeGroupOnly) },
            selectPreferred = { select(it, onlyBingeGroup = true) },
        )
    }

    private fun state(streams: List<StreamItem>, stillLoading: Boolean): StreamsUiState = StreamsUiState(
        groups = streams.map { AddonStreamGroup(it.addonName, it.addonId, listOf(it)) } +
            if (stillLoading) listOf(AddonStreamGroup("Pending", "pending", emptyList(), isLoading = true)) else emptyList(),
        isAnyLoading = stillLoading,
    )

    private fun stream(addonName: String, bingeGroup: String): StreamItem = StreamItem(
        name = addonName,
        url = "https://example.com/$addonName.mp4",
        addonName = addonName,
        addonId = addonName.lowercase(),
        behaviorHints = StreamBehaviorHints(bingeGroup = bingeGroup),
    )
}
