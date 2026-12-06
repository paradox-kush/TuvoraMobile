package com.nuvio.app.features.radar

import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertTrue

/** B320: the fixture start-time getter runs per sort/filter/row; it must not build strings or lists per call. */
class RadarTimestampAllocationTest {
    @Test
    fun `a fixture start time is parsed without allocating per call`() {
        val bean = ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean
        if (bean == null || !bean.isThreadAllocatedMemorySupported) return
        val ts = "2026-07-02T14:00:00"
        repeat(20_000) { radarTimestampToEpochMs(ts) }
        val id = Thread.currentThread().id
        val before = bean.getThreadAllocatedBytes(id)
        val n = 100_000
        var sink = 0L
        repeat(n) { sink += radarTimestampToEpochMs(ts) ?: 0 }
        val perCall = (bean.getThreadAllocatedBytes(id) - before) / n
        // The boxed Long? results (two of ~24 B; the JIT sometimes removes one) are allowed. The split-based parse
        // this replaced built a copy, three lists and ~8 substrings per call (several hundred bytes), so it fails this.
        assertTrue(perCall < 128, "startEpochMs must not build strings/lists per call: $perCall B/call (sink=$sink)")
    }
}
