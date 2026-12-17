package com.nuvio.app.features.trakt

import com.nuvio.app.core.sync.AppVisibility
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class TraktAutomaticRefreshTicksTest {

    @Test
    fun a_backgrounded_app_never_ticks() = runTest {
        val visibility = MutableStateFlow(AppVisibility.Background)
        var ticks = 0
        val job = launch { visibility.traktAutomaticRefreshTicks(intervalMs = 1_000L).collect { ticks++ } }

        advanceTimeBy(10_500L)
        runCurrent()

        assertEquals(0, ticks, "upstream polled Trakt every 5 min in the background; the tick is foreground-only")
        job.cancel()
    }

    @Test
    fun the_foreground_ticks_once_per_interval_and_stops_when_backgrounded() = runTest {
        val visibility = MutableStateFlow(AppVisibility.Foreground)
        var ticks = 0
        val job = launch { visibility.traktAutomaticRefreshTicks(intervalMs = 1_000L).collect { ticks++ } }

        advanceTimeBy(2_500L)
        runCurrent()
        assertEquals(2, ticks)

        visibility.value = AppVisibility.Background
        runCurrent()
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(2, ticks, "going to the background cancels the pending wait")

        visibility.value = AppVisibility.Foreground
        runCurrent()
        advanceTimeBy(500L)
        runCurrent()
        assertEquals(2, ticks, "a return to the foreground starts a fresh interval, not an immediate call")
        advanceTimeBy(600L)
        runCurrent()
        assertEquals(3, ticks)
        job.cancel()
    }
}
