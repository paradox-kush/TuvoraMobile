package com.nuvio.app.features.iptv

import com.nuvio.app.core.telemetry.RecordingTelemetryPort
import com.nuvio.app.core.telemetry.api.TelemetryAccess
import com.nuvio.app.features.iptv.content.IptvContentDb
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/**
 * Regression: at most one history fetch per playlist is in flight, and the second channel's [LoadSurface.GUIDE_HISTORY]
 * deadline only started once it held the playlist's gate. On Apple TV the focused row queues behind one or two
 * neighbour prefetches, so it spun for 40-60 s. The deadline now covers the wait.
 */
class CatchUpHistoryQueuedDeadlineTest {
    private val events = mutableListOf<Pair<String, Map<String, Any>>>()
    private val requestedStreams = mutableListOf<String>()

    /** Every table request takes [fetchMs] and then answers an empty table. */
    private inner class SlowPanel(private val fetchMs: Long) : IptvTransport {
        override suspend fun getText(url: String, dnsProvider: String?): String = throw IllegalStateException("HTTP 503")
        override suspend fun streamLines(url: String, userAgent: String?, dnsProvider: String?, onLine: (String) -> Unit) {
            if ("get_simple_data_table" in url) requestedStreams += url.substringAfter("stream_id=")
            delay(fetchMs)
            onLine("""{"epg_listings":[]}""")
        }
    }

    private companion object {
        val TEST_PLAYLISTS = listOf("slow", "queued")
    }

    private fun account(id: String) = XtreamAccount(
        id = id, name = "P", baseUrl = "http://queued-$id.test", username = "u", password = "p",
    )

    @BeforeTest
    fun setUp() {
        // The content database is a real file on the native (iOS) runner and outlives a run: a "fetched at" row
        // left by an earlier run keeps channel 1 fresh for 6 h, so it answered Idle without asking the panel and
        // both tests failed on every later run. Start each test with no history for its playlists.
        // The Android host runner has no database (the app reads it under runCatching too): nothing to clear there.
        runBlocking { TEST_PLAYLISTS.forEach { runCatching { IptvContentDb.clear(it) } } }
        BoundedLoad.resetReportsForTests()
        CatchUpEpgRepository.refusals = GuideHistoryRefusalPolicy(clock = { 5_000_000L })
        TelemetryAccess.register(RecordingTelemetryPort { name, props -> events += name to props })
    }

    @AfterTest
    fun tearDown() {
        BoundedLoad.stallOverrideMsForTests = null
        IptvTransport.current = IptvTransport.Platform
        TelemetryAccess.resetForTest()
        CatchUpEpgRepository.refusals = GuideHistoryRefusalPolicy(clock = { com.nuvio.app.features.trakt.TraktPlatformClock.nowEpochMs() })
    }

    @Test
    fun `a channel queued behind a slow fetch still ends within its own deadline`(): Unit = runBlocking {
        BoundedLoad.stallOverrideMsForTests = 400L
        IptvTransport.current = SlowPanel(fetchMs = 350L)
        val acc = account("slow")

        val first = async { CatchUpEpgRepository.ensureHistory(acc, 1) }
        delay(50L)
        val started = TimeSource.Monotonic.markNow()
        val second = CatchUpEpgRepository.ensureHistory(acc, 2)
        val elapsedMs = started.elapsedNow().inWholeMilliseconds

        assertEquals(LoadStatus.Empty, first.await(), "the first fetch answered inside its deadline")
        assertEquals(LoadStatus.Failed(timedOut = true), second, "the queued channel ran out of its deadline")
        // Old behaviour: ~300 ms queued + a fresh 400 ms deadline = ~700 ms.
        assertTrue(elapsedMs < 400L + 150L, "the deadline covers the wait: ended after $elapsedMs ms")
    }

    @Test
    fun `a fetch whose deadline ran out in the queue makes no request and no report and no policy record`(): Unit = runBlocking {
        BoundedLoad.stallOverrideMsForTests = 2_000L
        IptvTransport.current = SlowPanel(fetchMs = 400L)
        val acc = account("queued")
        // Two failures already: one more recorded failure would open the cooldown.
        repeat(2) { CatchUpEpgRepository.refusals.recordFailure(acc.id) }

        val first = async { CatchUpEpgRepository.ensureHistory(acc, 1) }
        delay(50L)
        BoundedLoad.stallOverrideMsForTests = 100L
        val second = CatchUpEpgRepository.ensureHistory(acc, 2)

        assertEquals(LoadStatus.Failed(timedOut = true), second, "a wait past the deadline ends Failed - never Empty")
        assertEquals(listOf("1"), requestedStreams, "the queued channel never reached the panel")
        assertTrue(events.none { it.first == "iptv_load" }, "nothing was asked so nothing is reported: $events")
        assertTrue(CatchUpEpgRepository.refusals.admit(acc.id), "a queue wait is not a refusal by the panel")
        first.await()
    }
}
