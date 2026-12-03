package com.nuvio.app.features.livetv

import com.nuvio.app.core.telemetry.RecordingTelemetryPort
import com.nuvio.app.core.telemetry.api.TelemetryAccess
import com.nuvio.app.features.iptv.BoundedLoad
import com.nuvio.app.features.iptv.LoadStatus
import com.nuvio.app.features.iptv.LoadSurface
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * DS lane M1: the docked guide read its lineup with `getOrDefault(emptyList())`, so a provider that failed drew an empty
 * channel column. A failed lineup read must show Failed (with Retry), never an empty guide.
 */
class LiveGuideColumnPolicyTest {

    @BeforeTest
    fun setUp() {
        BoundedLoad.stallOverrideMsForTests = 150L
        BoundedLoad.resetReportsForTests()
        TelemetryAccess.register(RecordingTelemetryPort { _, _ -> })
    }

    @AfterTest
    fun tearDown() {
        BoundedLoad.stallOverrideMsForTests = null
        TelemetryAccess.resetForTest()
    }

    @Test
    fun `a lineup that cannot be read shows Failed and never an empty guide`(): Unit = runBlocking {
        val outcome = BoundedLoad.run<List<LiveGuideChannel>>(LoadSurface.HUB_CATEGORIES, isEmpty = { it.isEmpty() }) {
            throw IllegalStateException("HTTP 513")
        }

        assertEquals(LiveGuideColumnPolicy.Show.FAILED, LiveGuideColumnPolicy.show(outcome.status, channelCount = 0))
    }

    @Test
    fun `a lineup that never answers shows Failed at its deadline`() {
        val loading = BoundedLoad.begin(LoadSurface.HUB_CATEGORIES, nowMs = 1_000L)

        assertEquals(LiveGuideColumnPolicy.Show.LOADING, LiveGuideColumnPolicy.show(BoundedLoad.effectiveAt(loading, 1_001L), 0))
        assertEquals(
            LiveGuideColumnPolicy.Show.FAILED,
            LiveGuideColumnPolicy.show(BoundedLoad.effectiveAt(loading, loading.deadlineAtMs), 0),
            "the UI ends the wait at the deadline even if the read never returns",
        )
    }

    @Test
    fun `a failed re-read keeps the lineup already on screen`() {
        assertEquals(LiveGuideColumnPolicy.Show.LINEUP, LiveGuideColumnPolicy.show(LoadStatus.Failed(timedOut = false), channelCount = 40))
    }

    @Test
    fun `a playlist with no live channels draws the empty grid`() {
        assertEquals(LiveGuideColumnPolicy.Show.LINEUP, LiveGuideColumnPolicy.show(LoadStatus.Empty, channelCount = 0))
    }
}
