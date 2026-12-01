package com.nuvio.app.core.db

import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * B302: the stores' SQL used to run on whatever thread called (very often Main) because a bare Mutex only
 * serialises, it never switches thread. These pin the properties [DbGate] exists for.
 */
class DbGateTest {

    private class Slow(val store: String, val ms: Long, val onMain: Boolean)

    private fun gate(
        dispatcher: CoroutineDispatcher,
        callerOnMain: () -> Boolean = { false },
        clock: () -> Long = { 0L },
        onSlow: (Slow) -> Unit = {},
    ) = DbGate(
        name = "test_store",
        dispatcher = dispatcher,
        slowThresholdMs = 1_000L,
        clockMs = clock,
        callerOnMain = callerOnMain,
        sink = { DbSlowOpSink { store, ms, onMain -> onSlow(Slow(store, ms, onMain)) } },
    )

    @Test
    fun `the block runs on the gate lane and never inline on the caller`() = runBlocking {
        val main = DbGateTestLane()
        val lane = DbGateTestLane()
        val gate = gate(lane)

        val sawCallerLane = atomic(false)
        val blockOnCallerLane = atomic(true)
        val blockOnGateLane = atomic(false)
        withContext(main) {
            sawCallerLane.value = main.isRunningHere
            gate.withLock {
                blockOnCallerLane.value = main.isRunningHere
                blockOnGateLane.value = lane.isRunningHere
            }
        }

        assertTrue(sawCallerLane.value, "sanity: the test caller really is on the main-like lane")
        assertFalse(blockOnCallerLane.value, "the SQL block must not run on the caller's (main-like) thread")
        assertTrue(blockOnGateLane.value, "the SQL block runs on the gate's own lane")
    }

    @Test
    fun `a block stuck on the gate lane does not stall the caller's lane`() = runBlocking {
        val main = DbGateTestLane()
        val lane = DbGateTestLane()
        val gate = gate(lane)
        val entered = atomic(false)
        val release = atomic(false)

        val blocked = launch(main) {
            gate.withLock {
                entered.value = true
                // A slow statement: occupies the gate lane's thread until released.
                while (!release.value) { /* spin */ }
            }
        }
        try {
            val deadline = withTimeoutOrNull(5_000) { while (!entered.value) delay(1) }
            assertTrue(deadline != null, "the block started")
            // If the SQL ran on the caller's lane, that lane would be wedged and this probe could never run.
            // The probe only sets a flag and the wait polls it from THIS thread: awaiting withContext(main)
            // instead would hang (not fail) on a wedged lane, because its cancellation needs that lane too.
            val probed = atomic(false)
            val probe = launch(main) { probed.value = true }
            val ran = withTimeoutOrNull(5_000) { while (!probed.value) delay(1) }
            assertTrue(ran != null, "the main-like lane stays responsive while the gate lane is busy")
            probe.cancel()
        } finally {
            release.value = true
        }
        blocked.join()
    }

    @Test
    fun `two concurrent callers never overlap inside the gate`() = runBlocking {
        // A multi-threaded dispatcher on purpose: with a serial one the mutex would never be contended.
        val gate = gate(Dispatchers.Default)
        val active = atomic(0)
        val maxActive = atomic(0)
        val done = atomic(0)

        (1..8).map {
            async(Dispatchers.Default) {
                repeat(25) {
                    gate.withLock {
                        val now = active.incrementAndGet()
                        while (true) {
                            val seen = maxActive.value
                            if (now <= seen || maxActive.compareAndSet(seen, now)) break
                        }
                        var spin = 0
                        repeat(2_000) { spin += it }
                        if (spin < 0) error("unreachable")
                        active.decrementAndGet()
                        done.incrementAndGet()
                    }
                }
            }
        }.awaitAll()

        assertEquals(200, done.value, "every block ran")
        assertEquals(1, maxActive.value, "the mutex still serialises the blocks")
    }

    @Test
    fun `a slow block is reported with the store name and whether the caller was on main`() = runBlocking {
        val main = DbGateTestLane()
        val lane = DbGateTestLane()
        var now = 0L
        val reports = mutableListOf<Slow>()
        val gate = gate(lane, callerOnMain = { main.isRunningHere }, clock = { now }, onSlow = { reports += it })

        // Fast op: not reported.
        gate.withLock { now += 999 }
        assertEquals(0, reports.size, "an op at or under the threshold is not reported")

        // Slow op from the main-like lane.
        withContext(main) { gate.withLock { now += 1_500 } }
        assertEquals(1, reports.size, "a slow op is reported once")
        assertEquals("test_store", reports[0].store)
        assertEquals(1_500L, reports[0].ms)
        assertTrue(reports[0].onMain, "the caller was on the main-like lane")

        // Inside the 60 s window another slow op is not a second event.
        now += 10_000
        gate.withLock { now += 2_000 }
        assertEquals(1, reports.size, "reports are rate limited per store")

        // After the window, from a non-main caller.
        now += 61_000
        gate.withLock { now += 2_000 }
        assertEquals(2, reports.size, "a later slow op reports again")
        assertFalse(reports[1].onMain, "this caller was not on main")
    }

    @Test
    fun `a throwing block surfaces its error and releases the gate`() = runBlocking {
        val gate = gate(DbGateTestLane())
        assertFailsWith<IllegalStateException> { gate.withLock<Unit> { error("boom") } }
        assertEquals(7, gate.withLock { 7 }, "the gate is usable after a failed block")
    }
}
