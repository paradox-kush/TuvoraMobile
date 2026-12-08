package com.nuvio.app.features.iptv

import com.nuvio.app.core.concurrent.StoppableDispatcher
import com.nuvio.app.core.telemetry.RecordingTelemetryPort
import com.nuvio.app.core.telemetry.api.TelemetryAccess
import com.nuvio.app.features.addons.HttpStatusException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class BoundedLoadTest {
    private val events = mutableListOf<Pair<String, Map<String, Any>>>()

    @BeforeTest
    fun setUp() {
        BoundedLoad.stallOverrideMsForTests = 150L
        BoundedLoad.resetReportsForTests()
        TelemetryAccess.register(RecordingTelemetryPort { name, props -> events += name to props })
    }

    @AfterTest
    fun tearDown() {
        BoundedLoad.stallOverrideMsForTests = null
        TelemetryAccess.resetForTest()
    }

    /**
     * Apple TV crash (lab C4, 2026-12-07): called from Swift, the caller's dispatcher is SKIE's per-call one, stopped
     * when the call returns. Work that ignored cancellation and finished after the deadline resumed on it: fatal.
     */
    @Test
    fun `work that outlives its caller never resumes on the caller dispatcher`(): Unit = runBlocking {
        val caller = StoppableDispatcher(Dispatchers.Default)
        val gate = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()

        val outcome = withContext(caller) {
            BoundedLoad.run<String>(LoadSurface.HUB_ROW) {
                withContext(NonCancellable) { gate.await() } // a blocking call that ignores cancellation
                finished.complete(Unit)
                "late"
            }
        }
        assertIs<LoadOutcome.Failed>(outcome)
        caller.stop() // what SKIE does once the Swift call has returned
        gate.complete(Unit)
        withTimeout(5_000) { finished.await() }

        assertEquals(0, caller.lateDispatches, "the late work resumed on the stopped caller dispatcher")
    }

    @Test
    fun `a provider that never answers ends as a timed-out failure`(): Unit = runBlocking {
        val outcome = BoundedLoad.run<List<String>>(LoadSurface.HUB_CATEGORIES) { awaitCancellation() }

        assertIs<LoadOutcome.Failed>(outcome)
        assertTrue(outcome.timedOut)
        assertEquals(LoadStatus.Failed(timedOut = true), outcome.status)
    }

    @Test
    fun `a failure is never reported as empty`(): Unit = runBlocking {
        val outcome = BoundedLoad.run<List<String>>(LoadSurface.HUB_ROW, isEmpty = { it.isEmpty() }) {
            throw IllegalStateException("HTTP 503")
        }

        assertIs<LoadOutcome.Failed>(outcome)
        assertEquals(false, outcome.timedOut)
    }

    @Test
    fun `an empty answer is empty and a full one is loaded`(): Unit = runBlocking {
        assertIs<LoadOutcome.Empty<*>>(BoundedLoad.run(LoadSurface.HUB_ROW, isEmpty = { it: List<Int> -> it.isEmpty() }) { emptyList() })
        assertIs<LoadOutcome.Loaded<*>>(BoundedLoad.run(LoadSurface.HUB_ROW, isEmpty = { it: List<Int> -> it.isEmpty() }) { listOf(1) })
    }

    @Test
    fun `progress keeps a slow but healthy import alive past the stall deadline`(): Unit = runBlocking {
        // 6 x 60 ms = 360 ms in total, more than twice the 150 ms stall, but never 150 ms without progress.
        val ticks = flow { repeat(6) { delay(60); emit(it) } }
        var extended = 0
        val outcome = BoundedLoad.run(LoadSurface.HUB_CATEGORIES, progress = ticks, onProgress = { extended++ }) {
            delay(360); "imported"
        }

        assertEquals(LoadOutcome.Loaded("imported"), outcome)
        assertTrue(extended >= 4, "each progress tick should push the deadline out (got $extended)")
    }

    @Test
    fun `an import the deadline gave up on keeps running when asked to`(): Unit = runBlocking {
        val finished = CompletableDeferred<Unit>()
        val outcome = BoundedLoad.run(LoadSurface.HUB_CATEGORIES, cancelOnTimeout = false) {
            delay(400); finished.complete(Unit); "late"
        }

        assertIs<LoadOutcome.Failed>(outcome)
        finished.await() // completes: the import was not cancelled by the deadline
    }

    @Test
    fun `the wait ends at the deadline even when the work ignores cancellation`(): Unit = runBlocking(Dispatchers.Default) {
        // A multi-threaded dispatcher, as in the app: the busy work holds one thread, the deadline another.
        val started = BoundedLoad.clock()
        val outcome = BoundedLoad.run(LoadSurface.HUB_ROW) {
            // A blocking busy-wait that never checks for cancellation.
            val end = BoundedLoad.clock() + 1_000
            while (BoundedLoad.clock() < end) { /* spin */ }
            "too late"
        }
        val waited = BoundedLoad.clock() - started

        assertIs<LoadOutcome.Failed>(outcome)
        assertTrue(waited < 900, "the caller must be released at the deadline, not when the work returns (waited ${waited}ms)")
    }

    @Test
    fun `live pause surface has its 20 second deadline and reports every outcome`() {
        assertEquals("live_pause", LoadSurface.LIVE_PAUSE.key)
        assertEquals(20_000L, LoadSurface.LIVE_PAUSE.stallMs)
        assertTrue(LoadSurface.LIVE_PAUSE.reportsEveryOutcome)
    }

    @Test
    fun `a loading status past its deadline reads as a timed-out failure`() {
        val loading = BoundedLoad.begin(LoadSurface.HUB_ROW, nowMs = 1_000)

        assertEquals(loading, BoundedLoad.effectiveAt(loading, nowMs = 1_100))
        assertEquals(LoadStatus.Failed(timedOut = true), BoundedLoad.effectiveAt(loading, nowMs = 1_150))
        assertEquals(LoadStatus.Loaded, BoundedLoad.effectiveAt(LoadStatus.Loaded, nowMs = 99_999))
    }

    @Test
    fun `progress pushes the deadline out`() {
        val loading = BoundedLoad.begin(LoadSurface.HUB_CATEGORIES, nowMs = 1_000)
        val later = BoundedLoad.progressed(loading, LoadSurface.HUB_CATEGORIES, nowMs = 1_100)

        assertIs<LoadStatus.Loading>(later)
        assertEquals(1_250, later.deadlineAtMs)
        assertEquals(LoadStatus.Empty, BoundedLoad.progressed(LoadStatus.Empty, LoadSurface.HUB_CATEGORIES))
    }

    @Test
    fun `page loads report every outcome and rows report only failures without the error message`(): Unit = runBlocking {
        BoundedLoad.run(LoadSurface.HUB_CATEGORIES, report = mapOf("source_type" to "xtream")) { "ok" }
        BoundedLoad.run(LoadSurface.HUB_ROW) { "ok" }
        BoundedLoad.run<String>(LoadSurface.HUB_ROW) { throw IllegalStateException("http://user:pass@host") }

        val loads = events.filter { it.first == "iptv_load" }.map { it.second }
        assertEquals(listOf("hub_categories" to "loaded", "hub_row" to "failed"), loads.map { it["surface"] to it["outcome"] })
        assertEquals("xtream", loads.first()["source_type"])
        assertEquals("IllegalStateException", loads.last()["error_type"])
        assertTrue(loads.none { props -> props.values.any { it.toString().contains("pass") } }, "no message, host or credential")
    }

    // B294 (reopened): a Stalker Series row that comes back EMPTY looked exactly like a row that never loaded, and nothing
    // said which - the reporter's hub_row loads left no trace at all. An empty row is now counted (capped, like failures).
    @Test
    fun `an empty hub row is reported and a full one still is not`(): Unit = runBlocking {
        BoundedLoad.run(LoadSurface.HUB_ROW, isEmpty = { it: List<Int> -> it.isEmpty() }, report = mapOf("source_type" to "stalker", "section" to "series")) { listOf(1) }
        BoundedLoad.run(LoadSurface.HUB_ROW, isEmpty = { it: List<Int> -> it.isEmpty() }, report = mapOf("source_type" to "stalker", "section" to "series")) { emptyList<Int>() }

        val loads = events.filter { it.first == "iptv_load" }.map { it.second }
        assertEquals(listOf("hub_row" to "empty"), loads.map { it["surface"] to it["outcome"] })
        assertEquals("series", loads.single()["section"])
    }

    @Test
    fun `empty hub row reports are capped per process like failures`(): Unit = runBlocking {
        repeat(25) { BoundedLoad.run(LoadSurface.HUB_ROW, isEmpty = { it: List<Int> -> it.isEmpty() }) { emptyList<Int>() } }

        assertEquals(10, events.count { it.first == "iptv_load" })
    }

    // Stands in for an R8-renamed class: phone 1.21.0 sent error_type=fb4 for a guide_history failure.
    private class fb4(message: String) : IllegalStateException(message)

    @Test
    fun `a failure of a renamed class reports its readable ancestor not the minified name`(): Unit = runBlocking {
        BoundedLoad.run<String>(LoadSurface.HUB_ROW) { throw fb4("portal said no") }
        BoundedLoad.run<String>(LoadSurface.HUB_ROW) { throw HttpStatusException(403, "http://host/x") }

        val loads = events.filter { it.first == "iptv_load" }.map { it.second["error_type"] }
        assertEquals(listOf<Any?>("IllegalStateException", "http_403"), loads)
    }
}
